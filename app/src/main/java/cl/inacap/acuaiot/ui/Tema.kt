package cl.inacap.acuaiot.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color

// Paleta tomada del mockup de referencia: fondo azul muy oscuro, acento cian y ámbar para la bomba.
private val EsquemaOscuro = darkColorScheme(
    primary = Color(0xFF4DD9F0),
    onPrimary = Color(0xFF00323B),
    primaryContainer = Color(0xFF0E3A44),
    onPrimaryContainer = Color(0xFFB8F1FF),
    secondary = Color(0xFFFFB787),
    onSecondary = Color(0xFF3A1D00),
    secondaryContainer = Color(0xFF4A2C14),
    onSecondaryContainer = Color(0xFFFFDCC2),
    background = Color(0xFF0A1016),
    onBackground = Color(0xFFE3EAF0),
    surface = Color(0xFF121A23),
    onSurface = Color(0xFFE3EAF0),
    surfaceVariant = Color(0xFF1B2632),
    onSurfaceVariant = Color(0xFF9FB0BF),
    outline = Color(0xFF3A4856),
    error = Color(0xFFFF6B6B),
    onError = Color(0xFF3B0004),
    errorContainer = Color(0xFF5C1A1F),
    onErrorContainer = Color(0xFFFFDAD9),
)

/** Tema único de la app (siempre oscuro). No usa el tema que generó la plantilla. */
@Composable
fun TemaAcua(contenido: @Composable () -> Unit) {
    MaterialTheme(colorScheme = EsquemaOscuro) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            contenido()
        }
    }
}
