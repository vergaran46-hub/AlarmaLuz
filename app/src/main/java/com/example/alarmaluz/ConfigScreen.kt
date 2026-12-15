package com.example.alarmaluz

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import kotlin.math.roundToInt

// Ciudades disponibles para el pronóstico de luz (sin pedir permiso de ubicación: mínimo privilegio)
private val ciudades = listOf(
    Triple("Copiapó", -27.37, -70.33), Triple("Vallenar", -28.58, -70.76), Triple("La Serena", -29.90, -71.25),
    Triple("Antofagasta", -23.65, -70.40), Triple("Santiago", -33.45, -70.67), Triple("Valparaíso", -33.05, -71.62),
    Triple("Concepción", -36.83, -73.05), Triple("Puerto Montt", -41.47, -72.94)
)

@Composable
fun ConfigScreen(nav: NavController, alSalir: () -> Unit) {
    val ctx = LocalContext.current
    val config = datoEnVivo(Repo.refUsuario("config"), Config())
    val yo = datoEnVivo(Repo.refAlarma("miembros/${Repo.uid}"), Miembro())
    // Valor local del slider; se guarda en Firebase solo al soltarlo
    var umbral by remember(yo.umbral) { mutableFloatStateOf(yo.umbral.toFloat()) }
    var estimada by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(yo.umbral, config.lat, config.lon) { estimada = Sol.horaEstimada(config.lat, config.lon, yo.umbral) }

    Pantalla(nav, "config", pestanas) {
        Text("Ajustes", fontSize = 22.sp, fontWeight = FontWeight.ExtraBold)

        // Umbral de luz (slider): se envía al Arduino
        Tarjeta {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Despertar con", fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                Text("${umbral.roundToInt()} lux", color = C.Ambar, fontSize = 24.sp, fontWeight = FontWeight.ExtraBold)
            }
            Slider(
                value = umbral, onValueChange = { umbral = it }, valueRange = 10f..2000f,
                onValueChangeFinished = {
                    Repo.actualizar(Repo.refAlarma("miembros/${Repo.uid}"), mapOf("umbral" to umbral.roundToInt()))
                }
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Poca luz", color = C.Gris, fontSize = 12.sp); Text("Mucha luz", color = C.Gris, fontSize = 12.sp)
            }
            Surface(color = C.AmbarFondo, shape = RoundedCornerShape(14.dp)) {
                val e = estimada
                Text(
                    if (e == null) "No se pudo estimar la hora con este umbral"
                    else "Con ${yo.umbral} lux, la alarma sonará entre las ${hora(e - 600_000)} y ${hora(e + 600_000)} según la luz solar de tu zona.",
                    color = C.Texto, fontSize = 13.sp, modifier = Modifier.padding(12.dp)
                )
            }
            Text("Se envía al Arduino apenas lo sueltas", color = C.Gris, fontSize = 12.sp)
        }

        // Ciudad para estimar la hora del amanecer
        Tarjeta {
            Menu("Ubicación", config.ciudad, ciudades.map { it.first }) { nombre ->
                val c = ciudades.first { it.first == nombre }
                Repo.actualizar(Repo.refUsuario("config"), mapOf("ciudad" to c.first, "lat" to c.second, "lon" to c.third))
            }
        }

        // Arduino vinculado
        Tarjeta {
            Text("Tu Arduino", fontWeight = FontWeight.Bold)
            Text("Vinculado a: ${Repo.arduinoGuardado ?: "ninguno todavía"}", color = C.Gris, fontSize = 13.sp)
            Text("La app solo se conecta a este Arduino y verifica la clave en cada conexión.", color = C.Gris, fontSize = 12.sp)
            TextButton(onClick = { Arduino.olvidar(ctx) }) { Text("Olvidar y buscar otro Arduino") }
        }

        OutlinedButton(onClick = { Arduino.detener(); Repo.cerrarSesion(); alSalir() }, modifier = Modifier.fillMaxWidth().height(52.dp)) {
            Text("Cerrar sesión", color = C.Texto, fontWeight = FontWeight.Bold)
        }
    }
}

// Fila con un menú desplegable de opciones
@Composable
fun Menu(texto: String, actual: String, opciones: List<String>, alElegir: (String) -> Unit) {
    var abierto by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(texto, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        Box {
            TextButton(onClick = { abierto = true }) { Text("$actual ▾") }
            DropdownMenu(expanded = abierto, onDismissRequest = { abierto = false }) {
                opciones.forEach { o -> DropdownMenuItem(text = { Text(o) }, onClick = { abierto = false; alElegir(o) }) }
            }
        }
    }
}
