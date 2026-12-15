package com.example.alarmaluz

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController

// Solo el dueño: estado del Arduino, la seguridad, internet y los celulares unidos
@Composable
fun ConexionesScreen(nav: NavController) {
    val ctx = LocalContext.current
    val conexiones = listaEnVivo(Repo.refAlarma("conexiones"), Conexion::class.java).map { it.second }
    val miembros = listaEnVivo(Repo.refAlarma("miembros"), Miembro::class.java).map { it.second }
    val lecturas = listaEnVivo(Repo.refAlarma("lecturas"), Lectura::class.java)
    val enLinea = datoEnVivo(Repo.conectado, false)
    val t = ahora()
    val invitados = conexiones.filter { it.rol == "invitado" }.sortedByDescending { enLineaReciente(it, t) }
    val ultimoEnvio = conexiones.filter { it.rol == "dueno" }.maxOfOrNull { it.ultimoDato } ?: 0L

    Pantalla(nav, "conexiones", pestanas()) {
        Text("Conexiones", fontSize = 22.sp, fontWeight = FontWeight.ExtraBold)

        Text("ARDUINO", color = C.Gris, fontWeight = FontWeight.Bold, fontSize = 13.sp)
        Tarjeta {
            Fila("Estado", if (Arduino.conectado) "Conectado" else "Desconectado", if (Arduino.conectado) C.Verde else C.Rojo)
            Fila("Bluetooth", if (Arduino.conectado) "Cifrado con clave" else "—")
            Fila("Vinculado a", Repo.arduinoGuardado ?: "Ninguno todavía")
            Fila("Lecturas recuperadas", "${lecturas.size}")
            Text(Arduino.estado, color = C.Gris, fontSize = 12.sp)
        }

        Text("INTERNET", color = C.Gris, fontWeight = FontWeight.Bold, fontSize = 13.sp)
        Tarjeta {
            Fila("Conexión", if (enLinea) "En línea" else "Sin conexión", if (enLinea) C.Verde else C.Rojo)
            Fila("Red", tipoRed(ctx))
            Fila("Firebase", if (enLinea) "Cifrado (TLS)" else "—")
            Fila("Última luz enviada", if (ultimoEnvio > 0) "hace ${duracion(t - ultimoEnvio)}" else "—")
        }

        Text("INVITADOS", color = C.Gris, fontWeight = FontWeight.Bold, fontSize = 13.sp)
        Tarjeta {
            if (invitados.isEmpty()) Text("Nadie se ha unido. Comparte el código que está en Ajustes.", color = C.Gris)
            invitados.forEach { m ->
                val umbral = miembros.firstOrNull { it.email == m.email }?.umbral
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Surface(shape = CircleShape, color = C.AmbarFondo, modifier = Modifier.size(40.dp)) {
                        Box(contentAlignment = Alignment.Center) { Text(m.email.take(1).uppercase(), color = C.Ambar, fontWeight = FontWeight.Bold) }
                    }
                    Column(Modifier.weight(1f)) {
                        Text(m.email, fontWeight = FontWeight.Bold)
                        Text("${m.modelo}${umbral?.let { " · despierta con $it lux" } ?: ""}", color = C.Gris, fontSize = 12.sp)
                    }
                    val on = enLineaReciente(m, t)
                    Text(if (on) "En línea" else "Desconectado", color = if (on) C.Verde else C.Gris,
                        fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
fun Fila(izq: String, der: String, color: Color = C.Texto) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(izq, color = C.Gris); Text(der, color = color, fontWeight = FontWeight.Bold)
    }
}
