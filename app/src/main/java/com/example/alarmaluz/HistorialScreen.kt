package com.example.alarmaluz

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController

@OptIn(ExperimentalMaterial3Api::class)   // FilterChip
@Composable
fun HistorialScreen(nav: NavController) {
    val historial = listaEnVivo(Repo.refAlarma("historial/${Repo.uid}"), Evento::class.java).map { it.second }
    val lecturas = listaEnVivo(Repo.refAlarma("lecturas"), Lectura::class.java).map { it.second }
    var mes by remember { mutableStateOf(false) }   // false = esta semana, true = este mes
    val desde = System.currentTimeMillis() - (if (mes) 30L else 7L) * 86_400_000
    val lista = historial.filter { it.sonoEn >= desde }.sortedByDescending { it.sonoEn }
    val tiempos = lista.filter { it.tipo == "sono" }.map { it.apagadaEn - it.sonoEn }

    Pantalla(nav, "historial", pestanas()) {
        Text("Historial", fontSize = 22.sp, fontWeight = FontWeight.ExtraBold)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = !mes, onClick = { mes = false }, label = { Text("Esta semana") })
            FilterChip(selected = mes, onClick = { mes = true }, label = { Text("Este mes") })
        }

        // Resumen
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Resumen("Promedio", if (tiempos.isEmpty()) "—" else duracion(tiempos.average().toLong()), "en despertar", Modifier.weight(1f))
            Resumen("Mejor", tiempos.minOrNull()?.let { duracion(it) } ?: "—", "tiempo", Modifier.weight(1f))
            Resumen("Alarmas", "${tiempos.size}", "sonaron", Modifier.weight(1f))
        }

        // Despertares
        Tarjeta {
            Text("Tus despertares", fontWeight = FontWeight.Bold)
            if (lista.isEmpty()) Text("Todavía no hay alarmas en este período", color = C.Gris)
            lista.forEach { ev ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(dia(ev.sonoEn), fontWeight = FontWeight.Bold)
                        Text(
                            if (ev.tipo == "sono") "Sonó ${hora(ev.sonoEn)} · ${ev.lux} lux · apagada ${hora(ev.apagadaEn)}"
                            else "Alarma desarmada",
                            color = C.Gris, fontSize = 12.sp
                        )
                    }
                    val d = ev.apagadaEn - ev.sonoEn
                    if (ev.tipo == "sono") Text(duracion(d), fontWeight = FontWeight.ExtraBold, color = if (d <= 180_000) C.Verde else C.Ambar)
                    else Text("No sonó", color = C.Gris, fontSize = 13.sp)
                }
            }
        }

        // Lecturas que el Arduino guardó mientras no tenía conexión
        Tarjeta {
            Text("Guardado por el Arduino sin conexión", fontWeight = FontWeight.Bold)
            val ultimas = lecturas.sortedByDescending { it.hora }.take(10)
            if (ultimas.isEmpty()) Text("Sin lecturas pendientes: el Arduino no ha perdido la conexión", color = C.Gris, fontSize = 13.sp)
            ultimas.forEach { l -> Fila("${dia(l.hora)} · ${hora(l.hora)}", "${l.lux} lux") }
            if (lecturas.size > 10) Text("y ${lecturas.size - 10} lecturas más", color = C.Gris, fontSize = 12.sp)
        }

        Text("Guardado en tu cuenta · se sincroniza entre celulares", color = C.Gris, fontSize = 12.sp,
            modifier = Modifier.align(Alignment.CenterHorizontally))
    }
}

@Composable
fun Resumen(titulo: String, valor: String, sub: String, modifier: Modifier) {
    Card(modifier, shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = C.Tarjeta)) {
        Column(Modifier.padding(12.dp)) {
            Text(titulo, color = C.Gris, fontSize = 11.sp)
            Text(valor, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold)
            Text(sub, color = C.Gris, fontSize = 11.sp)
        }
    }
}
