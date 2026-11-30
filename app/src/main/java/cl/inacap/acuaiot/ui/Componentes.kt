package cl.inacap.acuaiot.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cl.inacap.acuaiot.EntradaRegistro
import cl.inacap.acuaiot.TipoRegistro

@Composable
fun Tarjeta(modifier: Modifier = Modifier, contenido: @Composable ColumnScope.() -> Unit) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(
            Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            content = contenido,
        )
    }
}

/** Rótulo pequeño en mayúsculas y letra monoespaciada, como en el mockup. */
@Composable
fun Etiqueta(texto: String) {
    Text(
        texto.uppercase(),
        style = MaterialTheme.typography.labelSmall,
        fontFamily = FontFamily.Monospace,
        letterSpacing = 1.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
fun Insignia(texto: String, color: Color) {
    Surface(shape = RoundedCornerShape(50), color = color.copy(alpha = 0.16f)) {
        Text(
            texto,
            color = color,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}

/** Fila "etiqueta ........ valor". */
@Composable
fun Fila(etiqueta: String, valor: String) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(etiqueta, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(valor, style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace)
    }
}

@Composable
fun LineaRegistro(e: EntradaRegistro) {
    val c = MaterialTheme.colorScheme
    val color = when (e.tipo) {
        TipoRegistro.INFO -> c.onSurfaceVariant
        TipoRegistro.OK -> c.primary
        TipoRegistro.AVISO -> c.secondary
        TipoRegistro.ERROR -> c.error
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            e.hora,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
            color = c.onSurfaceVariant,
        )
        Text(
            "${e.origen}: ${e.texto}",
            style = MaterialTheme.typography.bodySmall,
            color = color,
            modifier = Modifier.weight(1f),
        )
    }
}

/** Barra horizontal de nivel con marcas en los umbrales de encendido (ámbar) y apagado (gris). */
@Composable
fun BarraNivel(nivel: Int, uon: Int?, uoff: Int?, modifier: Modifier = Modifier) {
    val c = MaterialTheme.colorScheme
    val pista = c.surfaceVariant
    val relleno = if (nivel < 10) c.error else c.primary
    val marcaOn = c.secondary
    val marcaOff = c.onSurfaceVariant
    Canvas(modifier.fillMaxWidth().height(36.dp)) {
        val w = size.width
        val h = size.height
        drawRoundRect(color = pista, size = size, cornerRadius = CornerRadius(h / 2f))
        val ancho = w * nivel.coerceIn(0, 100) / 100f
        if (ancho > 0f) {
            drawRoundRect(color = relleno, size = Size(ancho, h), cornerRadius = CornerRadius(h / 2f))
        }
        val grosor = 3.dp.toPx()
        if (uon != null) {
            val x = w * uon / 100f
            drawLine(color = marcaOn, start = Offset(x, 0f), end = Offset(x, h), strokeWidth = grosor)
        }
        if (uoff != null) {
            val x = w * uoff / 100f
            drawLine(color = marcaOff, start = Offset(x, 0f), end = Offset(x, h), strokeWidth = grosor)
        }
    }
}
