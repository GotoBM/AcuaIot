package cl.inacap.acuaiot.ui

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color

/** Texto corto para la insignia del estado del enlace (el texto completo es largo para una insignia). */
fun etiquetaEstadoEnlace(texto: String): String = when {
    texto == "Conectado" -> "ENLACE OK"
    texto.startsWith("Esperando") -> "ESPERANDO"
    texto.startsWith("Conectando") || texto.startsWith("Preparando") -> "CONECTANDO"
    texto.startsWith("Error") -> "ERROR"
    texto.startsWith("Enlace cortado") -> "ENLACE CORTADO"
    else -> "SIN ENLACE"
}

fun colorEstadoEnlace(texto: String, c: ColorScheme): Color = when (etiquetaEstadoEnlace(texto)) {
    "ENLACE OK" -> c.primary
    "ESPERANDO", "CONECTANDO" -> c.secondary
    else -> c.error
}
