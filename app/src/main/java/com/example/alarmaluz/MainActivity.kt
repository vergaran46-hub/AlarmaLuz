package com.example.alarmaluz

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.navigation.NavController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController

// Una sola Activity; las pantallas son destinos de Navigation Compose
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Repo.iniciar(this)
        setContent {
            LuzAlarmaTheme {
                Box(Modifier.fillMaxSize().background(C.Fondo)) { App() }
            }
        }
    }
}

// A dónde ir: sin sesión -> login; con sesión -> inicio
fun destino(): String {
    if (Repo.usuario == null) return "login"
    if (Repo.alarma != Repo.uid) Repo.prepararAlarma()
    return "inicio"
}

// Navega borrando el historial (para que "atrás" no vuelva al login)
fun NavController.irLimpio(ruta: String) = navigate(ruta) { popUpTo(graph.id) { inclusive = true } }

val rutasConPestanas = listOf("inicio", "historial", "config", "conexiones")

@Composable
fun App() {
    val nav = rememberNavController()
    val inicio = remember { destino() }
    val actual by nav.currentBackStackEntryAsState()

    // Mientras se está en las pestañas, el Arduino funciona aunque cambies de pantalla
    if ((actual?.destination?.route ?: "") in rutasConPestanas) Vigilante()

    NavHost(navController = nav, startDestination = inicio) {
        composable("login") { LoginScreen(alIngresar = { nav.irLimpio(destino()) }) }
        composable("inicio") { InicioScreen(nav) }
        composable("historial") { HistorialScreen(nav) }
        composable("config") {
            ConfigScreen(nav, alSalir = { nav.irLimpio("login") })
        }
        composable("conexiones") { ConexionesScreen(nav) }
    }
}
