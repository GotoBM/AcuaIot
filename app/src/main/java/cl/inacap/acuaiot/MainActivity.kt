package cl.inacap.acuaiot

import android.Manifest
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import cl.inacap.acuaiot.ui.PantallaConexion
import cl.inacap.acuaiot.ui.PantallaHistorial
import cl.inacap.acuaiot.ui.PantallaLogin
import cl.inacap.acuaiot.ui.PantallaNodo
import cl.inacap.acuaiot.ui.PantallaPanel
import cl.inacap.acuaiot.ui.TemaAcua

class MainActivity : ComponentActivity() {
    // Si el usuario niega el permiso la app sigue igual, solo que sin notificaciones.
    private val pedirPermisoNotificaciones =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Sesion.inicializar(applicationContext)
        Notificaciones.crearCanales(this)
        // POST_NOTIFICATIONS solo existe (y es peligroso) desde Android 13. Se pide una vez al abrir.
        if (savedInstanceState == null && !Notificaciones.tienePermiso(this) &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
        ) {
            pedirPermisoNotificaciones.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        // Tema siempre oscuro: los íconos de las barras del sistema deben ser claros.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        setContent {
            TemaAcua {
                var pantalla by rememberSaveable { mutableStateOf("conexion") }
                val usuario by Sesion.usuarioActual.collectAsState()

                // Sin sesión iniciada solo se ve el login, sin importar qué pantalla estaba guardada
                // (por ejemplo si Android reinició la app en segundo plano).
                when (if (usuario == null) "login" else pantalla) {
                    "login" -> PantallaLogin(onIngreso = { pantalla = "conexion" })
                    "nodo" -> PantallaNodo(onSalir = { pantalla = "conexion" })
                    "panel" -> PantallaPanel(onSalir = { pantalla = "conexion" })
                    "historial" -> PantallaHistorial(onVolver = { pantalla = "conexion" })
                    else -> PantallaConexion(
                        onListo = { destino -> pantalla = destino },
                        onCerrarSesion = {
                            Sesion.cerrarSesion()
                            pantalla = "conexion"
                        },
                        onHistorial = { pantalla = "historial" },
                    )
                }
            }
        }
    }
}
