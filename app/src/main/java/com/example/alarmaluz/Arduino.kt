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
import java.util.UUID

/*  CONEXIÓN BLUETOOTH (BLE) CON EL ARDUINO
    El sketch LuzAlarmaBLE tiene un servicio con 4 características (todo viaja cifrado):
        ...0001  luz        (Arduino -> app)  "64"
        ...0002  comando    (app -> Arduino)  HOLA:1234, ARMAR, DESARMAR, SONAR, PARAR, UMBRAL:150
        ...0003  estado     (Arduino -> app)  "R1234" al conectar, después "A1S0U100"
        ...0004  historial  (Arduino -> app)  "segundosAtras,lux" guardados sin conexión

    SEGURIDAD
        1. Clave compartida: la app y el Arduino tienen la misma CLAVE.
        2. Verificación: al conectar, el Arduino manda un número al azar (reto).
           La app responde HOLA:reto cifrado. Si no lo hace en 5 s, el Arduino corta.
        3. Cifrado: cada letra se corre según la clave (como César, pero con una clave larga).
           En cada conexión la clave empieza en otra posición (el reto), así el mismo
           comando se ve distinto cada vez.
        4. Solo tu Arduino: la primera vez se guarda su dirección y después solo se conecta a ese.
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
    private const val CLAVE = "LuzAlarma-INACAP-2026"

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
    private var reto = 0
    private val cola = ArrayDeque<() -> Unit>()
    private var ocupado = false

    // ---------- Permisos ----------
    fun permisos(): Array<String> =
        if (Build.VERSION.SDK_INT >= 31) arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

    fun tienePermisos(ctx: Context) =
        permisos().all { ContextCompat.checkSelfPermission(ctx, it) == PackageManager.PERMISSION_GRANTED }

    // ---------- Cifrado ----------
    fun cifrar(texto: String, inicio: Int): String = texto.mapIndexed { i, letra ->
        val c = letra.code - 32
        val paso = CLAVE[(inicio + i) % CLAVE.length].code - 32
        (32 + (c + paso) % 95).toChar()
    }.joinToString("")

    fun descifrar(texto: String, inicio: Int): String = texto.mapIndexed { i, letra ->
        val c = letra.code - 32
        val paso = CLAVE[(inicio + i) % CLAVE.length].code - 32
        (32 + (c - paso + 95) % 95).toChar()
    }.joinToString("")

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

    // Borra el Arduino guardado para poder vincular otro
    fun olvidar(ctx: Context) {
        detener()
        Repo.arduinoGuardado = null
        iniciar(ctx)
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
        estado = if (Repo.arduinoGuardado == null) "Buscando un Arduino LuzAlarma…" else "Buscando tu Arduino…"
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
            val guardado = Repo.arduinoGuardado
            val esElMio = guardado == null || guardado == resultado.device.address
            val ctx = contexto
            if (!esArduino || !esElMio || !buscando || ctx == null) return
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
                    estado = "Conectado, verificando la clave…"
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
                        if (!estado.startsWith("Clave")) estado = "Se perdió la conexión. Reconectando…"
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
                reto = 0
                listOf(LUZ, ESTADO, HISTORIAL).forEach { id -> servicio.getCharacteristic(id)?.let { activarAvisos(g, it) } }
                servicio.getCharacteristic(ESTADO)?.let { leer(g, it) }
                // Si en 8 s no se verificó la clave, se corta
                principal.postDelayed({
                    if (gatt == g && !conectado) {
                        estado = "Clave no verificada: el Arduino no respondió"
                        g.disconnect()
                    }
                }, 8_000)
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
            principal.post { recibir(g, c.uuid, valor); siguiente() }
        }

        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, valor: ByteArray, status: Int) {
            principal.post { recibir(g, c.uuid, valor); siguiente() }
        }

        @Suppress("DEPRECATION")
        @Deprecated("Android 12 o anterior")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT >= 33) return
            val valor = c.value ?: return
            principal.post { recibir(g, c.uuid, valor) }
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, valor: ByteArray) {
            principal.post { recibir(g, c.uuid, valor) }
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

    // ---------- Enviar comandos (siempre cifrados) ----------
    fun enviar(comando: String) {
        if (conectado) escribir(comando)
    }

    @Suppress("DEPRECATION")
    private fun escribir(texto: String) {
        val g = gatt ?: return
        val c = comandoChar ?: return
        encolar {
            val datos = cifrar(texto, reto).toByteArray(Charsets.US_ASCII)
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

    // ---------- Recibir datos (se descifran) ----------
    private fun recibir(g: BluetoothGatt, id: UUID, valor: ByteArray) {
        val texto = String(valor, Charsets.US_ASCII)
        if (texto.isEmpty()) return
        when (id) {
            ESTADO -> if (!conectado) verificar(g, texto) else leerEstado(descifrar(texto, reto))
            LUZ -> if (conectado) descifrar(texto, reto).toIntOrNull()?.let { luz = it }
            HISTORIAL -> if (conectado) {
                val p = descifrar(texto, reto).split(",")
                val segundos = p.getOrNull(0)?.toLongOrNull()
                val lux = p.getOrNull(1)?.toIntOrNull()
                if (segundos != null && lux != null) alRecibirHistorial(segundos, lux)
            }
        }
    }

    // Primero llega el reto "R1234" (cifrado desde el inicio de la clave). La app responde HOLA:1234.
    // Después llega el estado cifrado con el reto: si se descifra bien, el Arduino tiene nuestra clave.
    private fun verificar(g: BluetoothGatt, texto: String) {
        if (reto == 0) {
            val mensaje = descifrar(texto, 0)
            val numero = mensaje.drop(1).toIntOrNull()
            if (mensaje.length == 5 && mensaje.startsWith("R") && numero != null) {
                reto = numero
                escribir("HOLA:$reto")
            } else {
                estado = "Clave incorrecta: ese aparato no es tu Arduino"
                g.disconnect()
            }
        } else {
            val estadoArduino = descifrar(texto, reto)
            if (FORMATO_ESTADO.matches(estadoArduino)) {
                conectado = true
                estado = "Conectado y verificado"
                if (Repo.arduinoGuardado == null) Repo.arduinoGuardado = g.device.address
                leerEstado(estadoArduino)
            } else {
                estado = "Clave incorrecta: ese aparato no es tu Arduino"
                g.disconnect()
            }
        }
    }

    // "A1S0U100" -> armada, sonando, umbral
    private val FORMATO_ESTADO = Regex("A(\\d)S(\\d)U(\\d+)")

    private fun leerEstado(texto: String) {
        val partes = FORMATO_ESTADO.find(texto)?.groupValues ?: return
        armada = partes[1] == "1"
        sonando = partes[2] == "1"
        umbral = partes[3].toIntOrNull() ?: umbral
    }
}
