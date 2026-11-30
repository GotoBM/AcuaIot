package cl.inacap.acuaiot.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.padding
import cl.inacap.acuaiot.Sesion

/** Panel de control: barra inferior con Dashboard, Enlace, Reglas e Historial. */
@Composable
fun PantallaPanel(onSalir: () -> Unit) {
    if (!Sesion.activa) {
        LaunchedEffect(Unit) { onSalir() }
        return
    }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val c = MaterialTheme.colorScheme

    val pestanas = listOf(
        "Dashboard" to Icons.Default.Home,
        "Enlace" to Icons.Default.Share,
        "Reglas" to Icons.Default.Settings,
        "Historial" to Icons.Default.DateRange,
    )

    Scaffold(
        containerColor = c.background,
        bottomBar = {
            NavigationBar(containerColor = c.surface) {
                pestanas.forEachIndexed { i, (nombre, icono) ->
                    NavigationBarItem(
                        selected = tab == i,
                        onClick = { tab = i },
                        icon = { Icon(icono, contentDescription = null) },
                        label = { Text(nombre) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = c.primary,
                            selectedTextColor = c.primary,
                            indicatorColor = c.primaryContainer,
                            unselectedIconColor = c.onSurfaceVariant,
                            unselectedTextColor = c.onSurfaceVariant,
                        ),
                    )
                }
            }
        },
    ) { relleno ->
        val m = Modifier.padding(relleno)
        when (tab) {
            0 -> PanelDashboard(m)
            1 -> PanelEnlace(m, onDesconectar = {
                Sesion.cerrar()
                onSalir()
            })
            2 -> PanelReglas(m)
            else -> PanelHistorial(m)
        }
    }
}
