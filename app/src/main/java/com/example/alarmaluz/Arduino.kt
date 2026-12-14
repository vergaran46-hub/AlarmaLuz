package com.example.alarmaluz

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

/*  CONEXIÓN BLUETOOTH (BLE) CON EL ARDUINO
    El sketch LuzAlarmaBLE tiene un servicio con 4 características:
        ...0001  luz        (Arduino -> app)  número en lux
        ...0002  comando    (app -> Arduino)  ARMAR, DESARMAR, SONAR, PARAR, UMBRAL:150
        ...0003  estado     (Arduino -> app)  armada=1;sonando=0;umbral=100
        ...0004  historial  (Arduino -> app)  "segundosAtras,lux" guardados sin conexión
*/
@SuppressLint("MissingPermission")
object Arduino {

    // ---------- Identificadores del sketch ----------
    private val SERVICIO = UUID.fromString("19b10000-e8f2-537e-4f6c-d104768a1214")
    private val LUZ = UUID.fromString("19b10001-e8f2-537e-4f6c-d104768a1214")
    private val COMANDO = UUID.fromString("19b10002-e8f2-537e-4f6c-d104768a1214")
    private val ESTADO = UUID.fromString("19b10003-e8f2-537e-4f6c-d104768a1214")
    private val HISTORIAL = UUID.fromString("19b10004-e8f2-537e-4f6c-d104768a1214")
    private val AVISOS = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    private const val NOMBRE = "LuzAlarma"

    // ---------- Lo que muestran las pantallas ----------
    var estado by mutableStateOf("Desconectado")
    var conectado by mutableStateOf(false)
    var luz by mutableStateOf<Int?>(null)
    var armada by mutableStateOf(true)
    var sonando by mutableStateOf(false)
    var umbral by mutableIntStateOf(100)
    var perdidas by mutableIntStateOf(0)

    var alRecibirHistorial: (Long, Int) -> Unit = { _, _ -> }

    private val principal = Handler(Looper.getMainLooper())
    private var contexto: Context? = null
    private var gatt: BluetoothGatt? = null
    private var comandoChar: BluetoothGattCharacteristic? = null
    private var activo = false
    private var buscando = false
    private val cola = ArrayDeque<() -> Unit>()
    private var ocupado = false

    // ---------- Permisos ----------
    fun permisos(): Array<String> =
        if (Build.VERSION.SDK_INT >= 31) arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

    fun tienePermisos(ctx: Context) =
        permisos().all { ContextCompat.checkSelfPermission(ctx, it) == PackageManager.PERMISSION_GRANTED }

    // ---------- Iniciar y detener ----------
    fun iniciar(ctx: Context) {
        contexto = ctx.applicationContext
        activo = true
        if (!conectado && gatt == null) buscar()
    }

    fun detener() {
        activo = false
        principal.removeCallbacksAndMessages(null)
        detenerBusqueda()
        gatt?.disconnect()
        gatt?.close()
        gatt = null
        comandoChar = null
        cola.clear()
        ocupado = false
        conectado = false
        luz = null
        estado = "Desconectado"
    }

    // ---------- Buscar el Arduino ----------
    private fun adaptador(): BluetoothAdapter? = contexto?.getSystemService(BluetoothManager::class.java)?.adapter

    private fun buscar() {
        val ctx = contexto ?: return
        if (!activo || buscando || gatt != null) return
        if (!tienePermisos(ctx)) {
            estado = "Faltan permisos de Bluetooth"
            return
        }
        val bt = adaptador()
        if (bt == null || !bt.isEnabled) {
            estado = "Bluetooth apagado: actívalo en el celular"
            reintentar(5_000)
            return
        }
        val escaner = bt.bluetoothLeScanner
        if (escaner == null) {
            reintentar(5_000)
            return
        }
        estado = "Buscando el Arduino…"
        buscando = true
        val ajustes = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        escaner.startScan(null, ajustes, alEscanear)
        principal.postDelayed({
            if (buscando) {
                detenerBusqueda()
                estado = "No se encontró el Arduino. Reintentando…"
                reintentar(5_000)
            }
        }, 10_000)
    }

    private fun detenerBusqueda() {
        if (!buscando) return
        buscando = false
        try {
            adaptador()?.bluetoothLeScanner?.stopScan(alEscanear)
        } catch (e: Exception) {
        }
    }

    private fun reintentar(ms: Long) {
        if (activo) principal.postDelayed({ buscar() }, ms)
    }

    private val alEscanear = object : ScanCallback() {
        override fun onScanResult(tipo: Int, resultado: ScanResult) {
            val registro = resultado.scanRecord
            val esArduino = registro?.serviceUuids?.contains(ParcelUuid(SERVICIO)) == true || registro?.deviceName == NOMBRE
            val ctx = contexto
            if (!esArduino || !buscando || ctx == null) return
            detenerBusqueda()
            estado = "Conectando…"
            gatt = resultado.device.connectGatt(ctx, false, alCambiar, BluetoothDevice.TRANSPORT_LE)
        }

        override fun onScanFailed(codigo: Int) {
            buscando = false
            estado = "Error al buscar ($codigo). Reintentando…"
            reintentar(5_000)
        }
    }

    // ---------- Conexión ----------
    private val alCambiar = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, nuevoEstado: Int) {
            principal.post {
                if (nuevoEstado == BluetoothProfile.STATE_CONNECTED) {
                    estado = "Conectado, preparando…"
                    g.discoverServices()
                } else if (nuevoEstado == BluetoothProfile.STATE_DISCONNECTED) {
                    g.close()
                    if (gatt == g) gatt = null
                    comandoChar = null
                    cola.clear()
                    ocupado = false
                    if (conectado) perdidas++
                    conectado = false
                    if (activo) {
                        estado = "Se perdió la conexión. Reconectando…"
                        reintentar(2_000)
                    }
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            principal.post {
                val servicio = g.getService(SERVICIO)
                if (servicio == null) {
                    estado = "Ese dispositivo no es LuzAlarma"
                    g.disconnect()
                    return@post
                }
                comandoChar = servicio.getCharacteristic(COMANDO)
                listOf(LUZ, ESTADO, HISTORIAL).forEach { id -> servicio.getCharacteristic(id)?.let { activarAvisos(g, it) } }
                listOf(LUZ, ESTADO).forEach { id -> servicio.getCharacteristic(id)?.let { leer(g, it) } }
                conectado = true
                estado = "Conectado"
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            principal.post { siguiente() }
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            principal.post { siguiente() }
        }

        @Suppress("DEPRECATION")
        @Deprecated("Android 12 o anterior")
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            if (Build.VERSION.SDK_INT >= 33) return
            val valor = c.value ?: byteArrayOf()
            principal.post { recibir(c.uuid, valor); siguiente() }
        }

        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, valor: ByteArray, status: Int) {
            principal.post { recibir(c.uuid, valor); siguiente() }
        }

        @Suppress("DEPRECATION")
        @Deprecated("Android 12 o anterior")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT >= 33) return
            val valor = c.value ?: return
            principal.post { recibir(c.uuid, valor) }
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, valor: ByteArray) {
            principal.post { recibir(c.uuid, valor) }
        }
    }

    // ---------- Cola de operaciones (BLE hace una a la vez) ----------
    private fun encolar(operacion: () -> Unit) {
        cola.addLast(operacion)
        if (!ocupado) siguiente()
    }

    private fun siguiente() {
        val operacion = cola.removeFirstOrNull()
        if (operacion == null) {
            ocupado = false
            return
        }
        ocupado = true
        operacion()
    }

    @Suppress("DEPRECATION")
    private fun activarAvisos(g: BluetoothGatt, c: BluetoothGattCharacteristic) = encolar {
        g.setCharacteristicNotification(c, true)
        val d = c.getDescriptor(AVISOS)
        val ok = when {
            d == null -> false
            Build.VERSION.SDK_INT >= 33 ->
                g.writeDescriptor(d, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothStatusCodes.SUCCESS
            else -> {
                d.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                g.writeDescriptor(d)
            }
        }
        if (!ok) siguiente()
    }

    private fun leer(g: BluetoothGatt, c: BluetoothGattCharacteristic) = encolar {
        if (!g.readCharacteristic(c)) siguiente()
    }

    // ---------- Enviar comandos ----------
    @Suppress("DEPRECATION")
    fun enviar(comando: String) {
        val g = gatt ?: return
        val c = comandoChar ?: return
        if (!conectado) return
        encolar {
            val datos = comando.toByteArray(Charsets.UTF_8)
            val ok = if (Build.VERSION.SDK_INT >= 33) {
                g.writeCharacteristic(c, datos, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == BluetoothStatusCodes.SUCCESS
            } else {
                c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                c.value = datos
                g.writeCharacteristic(c)
            }
            if (!ok) siguiente()
        }
    }

    // ---------- Recibir datos ----------
    private fun recibir(id: UUID, valor: ByteArray) {
        when (id) {
            LUZ -> luz = if (valor.size >= 4) ByteBuffer.wrap(valor).order(ByteOrder.LITTLE_ENDIAN).int else valor.firstOrNull()?.toInt()
            ESTADO -> {
                val partes = String(valor, Charsets.UTF_8).split(";")
                    .mapNotNull { p -> p.split("=").takeIf { it.size == 2 }?.let { it[0] to it[1] } }
                    .toMap()
                partes["armada"]?.let { armada = it == "1" }
                partes["sonando"]?.let { sonando = it == "1" }
                partes["umbral"]?.toIntOrNull()?.let { umbral = it }
            }
            HISTORIAL -> {
                val p = String(valor, Charsets.UTF_8).split(",")
                val segundos = p.getOrNull(0)?.trim()?.toLongOrNull()
                val lux = p.getOrNull(1)?.trim()?.toIntOrNull()
                if (segundos != null && lux != null) alRecibirHistorial(segundos, lux)
            }
        }
    }
}
