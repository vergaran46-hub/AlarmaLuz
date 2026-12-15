package com.example.alarmaluz

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import kotlin.math.abs

val pestanas = listOf(
    Pestana("inicio", "Inicio", Icons.Default.Home),
    Pestana("historial", "Historial", Icons.Default.DateRange),
    Pestana("config", "Ajustes", Icons.Default.Settings),
    Pestana("conexiones", "Conexiones", Icons.Default.Person)
)

// ---------- Lo que trabaja por detrás (no dibuja nada) ----------
// Se conecta al Arduino, le manda las órdenes y decide cuándo suena.
@Composable
fun Vigilante() {
    val ctx = LocalContext.current
    val enLinea = datoEnVivo(Repo.conectado, false)
    val estado = datoEnVivo(Repo.refAlarma("estado"), Estado())
    val yo = datoEnVivo(Repo.refAlarma("miembros/${Repo.uid}"), Miembro())
    Latido(enLinea)

    LaunchedEffect(enLinea) {
        if (enLinea) {
            Repo.registrarDispositivo()
            Repo.actualizar(Repo.refAlarma("estado"), mapOf("admin" to Repo.email))
        } else Repo.descartarPendientes()   // sin internet: no dejar órdenes en cola
    }

    // ---------- Conexión con el Arduino ----------
    val pedirPermisos = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        if (r.values.all { it }) Arduino.iniciar(ctx)
    }
    LaunchedEffect(Unit) {
        if (Arduino.tienePermisos(ctx)) Arduino.iniciar(ctx) else pedirPermisos.launch(Arduino.permisos())
    }
    LaunchedEffect(Arduino.perdidas) {
        if (Arduino.perdidas > 0) Toast.makeText(ctx, "Se perdió la conexión con el Arduino. Reconectando…", Toast.LENGTH_LONG).show()
    }
    DisposableEffect(Unit) {
        Arduino.alRecibirHistorial = { segundos, lux -> Repo.agregarLectura(System.currentTimeMillis() - segundos * 1000, lux) }
        onDispose { }
    }
    // Solo el celular que estuvo conectado avisa en Firebase si el Arduino se desconecta
    var estuvoConectado by remember { mutableStateOf(false) }
    LaunchedEffect(Arduino.conectado, enLinea) {
        if (!enLinea) return@LaunchedEffect
        if (Arduino.conectado) {
            estuvoConectado = true
            Repo.actualizar(Repo.refAlarma("estado"), mapOf("arduino" to true))
        } else if (estuvoConectado) {
            Repo.actualizar(Repo.refAlarma("estado"), mapOf("arduino" to false))
        }
    }

    // ---------- Órdenes al Arduino ----------
    var buzzerEncendido by remember { mutableStateOf(false) }
    LaunchedEffect(Arduino.conectado, estado.armada) {
        if (Arduino.conectado) Arduino.enviar(if (estado.armada) "ARMAR" else "DESARMAR")
    }
    LaunchedEffect(Arduino.conectado, yo.umbral) {
        if (Arduino.conectado) Arduino.enviar("UMBRAL:${yo.umbral}")
    }
    LaunchedEffect(Arduino.conectado, yo.sonando) {
        if (!Arduino.conectado) return@LaunchedEffect
        if (yo.sonando) {
            Arduino.enviar("SONAR")
            buzzerEncendido = true
        } else if (buzzerEncendido) {
            Arduino.enviar("PARAR")
            buzzerEncendido = false
        }
    }

    // ---------- Luz y amanecer ----------
    var ultimaEnviada by remember { mutableIntStateOf(-100) }
    var estabaOscuro by remember { mutableStateOf(false) }
    val luz = Arduino.luz
    LaunchedEffect(luz, yo.umbral, enLinea, Arduino.conectado) {
        // Sin Arduino no se usa una luz vieja: el Arduino suena solo y guarda las lecturas
        if (!Arduino.conectado || luz == null) return@LaunchedEffect
        if (abs(luz - ultimaEnviada) >= 3) {
            Repo.actualizar(Repo.refAlarma("estado"), mapOf("luz" to luz))
            Repo.marcarDato()
            ultimaEnviada = luz
        }
        // Amanecer: la luz pasa de estar bajo el umbral a estar sobre él.
        // Margen: para volver a "oscuro" debe bajar 20 % bajo el umbral (evita que suene una y otra vez).
        val margen = maxOf(10, yo.umbral / 5)
        when {
            luz < yo.umbral - margen -> estabaOscuro = true
            luz >= yo.umbral -> {
                if (estabaOscuro && estado.armada && !yo.sonando) {
                    Repo.actualizar(Repo.refAlarma("miembros/${Repo.uid}"),
                        mapOf("sonando" to true, "sonoEn" to System.currentTimeMillis(), "luzAlSonar" to luz))
                }
                estabaOscuro = false
            }
        }
    }
}

// ---------- Pantalla Inicio ----------
@Composable
fun InicioScreen(nav: NavController) {
    val ctx = LocalContext.current
    val estado = datoEnVivo(Repo.refAlarma("estado"), Estado())
    val yo = datoEnVivo(Repo.refAlarma("miembros/${Repo.uid}"), Miembro())
    val config = datoEnVivo(Repo.refUsuario("config"), Config())
    val enLinea = datoEnVivo(Repo.conectado, false)
    val t = ahora(5_000)

    // Si este celular está conectado al Arduino lee la luz directo; si no, la ve en Firebase
    val arduinoOk = Arduino.conectado || estado.arduino
    val luz: Int? = if (Arduino.conectado) Arduino.luz else estado.luz

    var permisosOk by remember { mutableStateOf(Arduino.tienePermisos(ctx)) }
    val pedirPermisos = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        permisosOk = r.values.all { it }
        if (permisosOk) Arduino.iniciar(ctx)
    }
    LaunchedEffect(Arduino.estado) { permisosOk = Arduino.tienePermisos(ctx) }

    var estimada by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(config.lat, config.lon, yo.umbral, t / 3_600_000) {
        estimada = Sol.horaEstimada(config.lat, config.lon, yo.umbral)
    }

    fun apagar() {
        if (!yo.sonando) return
        Repo.agregarEvento(Repo.uid, Evento("sono", yo.sonoEn, System.currentTimeMillis(), yo.luzAlSonar))
        Repo.actualizar(Repo.refAlarma("miembros/${Repo.uid}"), mapOf("sonando" to false))
    }

    Pantalla(nav, "inicio", pestanas) {
        Encabezado("Tu alarma de luz", "Hola, ${Repo.email.substringBefore("@")}") {
            if (!enLinea) ChipConexion(false, "")
        }

        // ---------- Alarma sonando ----------
        if (yo.sonando) {
            Surface(color = RojoFondo, shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Buenos días", color = C.Rojo, fontSize = 26.sp, fontWeight = FontWeight.ExtraBold)
                    Text("El Arduino está sonando: ya hay ${yo.luzAlSonar} lux en la ventana", color = C.Gris,
                        textAlign = TextAlign.Center)
                    Button(
                        onClick = { apagar() },
                        colors = ButtonDefaults.buttonColors(containerColor = C.Rojo, contentColor = C.Texto),
                        shape = RoundedCornerShape(32.dp), modifier = Modifier.fillMaxWidth().height(64.dp)
                    ) {
                        Icon(Icons.Default.Close, null)
                        Text("  Apagar alarma", fontSize = 18.sp, fontWeight = FontWeight.ExtraBold)
                    }
                }
            }
        }

        // ---------- Arduino ----------
        Tarjeta {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Arduino", fontWeight = FontWeight.Bold, fontSize = 16.sp, modifier = Modifier.weight(1f))
                if (arduinoOk) Chip("● Conectado", C.Verde, C.VerdeFondo)
                else Chip("● Desconectado", C.Rojo, C.AmbarFondo)
            }
            when {
                !permisosOk -> {
                    Text("Para conectarte al Arduino, la app necesita el permiso de Dispositivos cercanos.", color = C.Gris, fontSize = 13.sp)
                    Button(onClick = { pedirPermisos.launch(Arduino.permisos()) }, modifier = Modifier.fillMaxWidth()) {
                        Text("Dar permiso de Bluetooth")
                    }
                }
                Arduino.conectado -> Text("Conexión cifrada con clave · solo tu Arduino", color = C.Gris, fontSize = 13.sp)
                arduinoOk -> Text("Conectado a tu otro celular", color = C.Gris, fontSize = 13.sp)
                else -> {
                    Text(Arduino.estado, color = C.Ambar, fontSize = 13.sp)
                    Surface(color = C.AmbarFondo, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp)) {
                            Text("Sin conexión con el Arduino", color = C.Rojo, fontWeight = FontWeight.Bold)
                            Text("El Arduino sigue funcionando solo: suena si hay luz y guarda las lecturas. " +
                                "La app se reconecta sola y al volver recibe lo guardado.", color = C.Gris, fontSize = 12.sp)
                        }
                    }
                }
            }
        }

        // ---------- Luz en la ventana ----------
        Tarjeta {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (arduinoOk) "Luz en la ventana" else "Última luz recibida", color = C.Gris, modifier = Modifier.weight(1f))
                when {
                    yo.sonando -> Chip("SONANDO", C.Rojo, C.AmbarFondo)
                    estado.armada -> Chip("ARMADA", C.Ambar, C.AmbarFondo)
                    else -> Chip("DESARMADA", C.Gris, C.Pista)
                }
            }
            Box(Modifier.size(190.dp).align(Alignment.CenterHorizontally), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(
                    progress = { ((luz ?: 0).toFloat() / yo.umbral).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxSize(), color = if (arduinoOk) C.Ambar else C.Gris,
                    trackColor = C.Pista, strokeWidth = 12.dp
                )
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(luz?.toString() ?: "—", fontSize = 52.sp, fontWeight = FontWeight.ExtraBold,
                        color = if (arduinoOk) C.Texto else C.Gris)
                    Text("lux", color = C.Gris)
                }
            }
            Text("La alarma suena a los ${yo.umbral} lux", color = C.Gris, fontSize = 13.sp,
                textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
        }

        // ---------- Armar / desarmar ----------
        Tarjeta {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Alarma armada", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    Text("El buzzer del Arduino suena al amanecer", color = C.Gris, fontSize = 12.sp)
                }
                Switch(checked = estado.armada, onCheckedChange = { on ->
                    Repo.actualizar(Repo.refAlarma("estado"), mapOf("armada" to on))
                    if (!on && yo.sonando) {
                        Repo.actualizar(Repo.refAlarma("miembros/${Repo.uid}"), mapOf("sonando" to false))
                        Repo.agregarEvento(Repo.uid, Evento(tipo = "desarmada", sonoEn = System.currentTimeMillis()))
                    }
                })
            }
        }

        // ---------- Hora estimada ----------
        Tarjeta {
            val e = estimada
            if (e == null) Text("Sin estimación del amanecer (revisa internet o baja el umbral)", color = C.Gris, fontSize = 13.sp)
            else {
                Row {
                    Column(Modifier.weight(1f)) {
                        Text("Sonará aprox.", color = C.Gris, fontSize = 12.sp)
                        Text(hora(e), fontSize = 26.sp, fontWeight = FontWeight.ExtraBold)
                    }
                    Column(Modifier.weight(1f)) {
                        Text("Faltan", color = C.Gris, fontSize = 12.sp)
                        Text(duracion(e - t), fontSize = 26.sp, fontWeight = FontWeight.ExtraBold)
                    }
                }
                Text("Según la luz solar pronosticada para ${config.ciudad}", color = C.Gris, fontSize = 12.sp)
            }
        }

        // ---------- Probar el Arduino ----------
        if (Arduino.conectado) Tarjeta {
            Text("Probar el Arduino", fontWeight = FontWeight.Bold)
            Text("En el Arduino: ${if (Arduino.armada) "armada" else "desarmada"} · " +
                "${if (Arduino.sonando) "sonando" else "en silencio"} · umbral ${Arduino.umbral} lux",
                color = C.Gris, fontSize = 12.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { Arduino.enviar("SONAR") }, modifier = Modifier.weight(1f)) {
                    Text("Probar buzzer", color = C.Texto)
                }
                OutlinedButton(onClick = { Arduino.enviar("PARAR") }, modifier = Modifier.weight(1f)) {
                    Text("Parar", color = C.Texto)
                }
            }
        }
    }
}

private val RojoFondo = Color(0xFF3A1D1D)
