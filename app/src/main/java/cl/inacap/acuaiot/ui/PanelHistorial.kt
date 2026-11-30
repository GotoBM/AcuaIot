package cl.inacap.acuaiot.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import cl.inacap.acuaiot.EntradaRegistro
import cl.inacap.acuaiot.Sesion
import cl.inacap.acuaiot.TipoRegistro
import cl.inacap.acuaiot.datos.Evento
import cl.inacap.acuaiot.datos.Lectura
import cl.inacap.acuaiot.datos.ResumenLecturas
import cl.inacap.acuaiot.protocolo.Reglas
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val LIMITE_LISTA = 50
private const val PUNTOS_CURVA = 120
private const val REFRESCO_MS = 2_000L

/**
 * Historial guardado en SQLite (Hito 6): lecturas del nivel y eventos. Sobrevive al cierre de la app.
 * Se refresca solo cada 2 s mientras está a la vista. Con [onVolver] muestra un botón para salir
 * (cuando se abre desde la pantalla de conexión, sin enlace activo).
 */
@Composable
fun PanelHistorial(modifier: Modifier = Modifier, onVolver: (() -> Unit)? = null) {
    val c = MaterialTheme.colorScheme
    var vista by rememberSaveable { mutableStateOf("lecturas") }
    var lecturas by remember { mutableStateOf<List<Lectura>>(emptyList()) }
    var eventos by remember { mutableStateOf<List<Evento>>(emptyList()) }
    var resumen by remember { mutableStateOf<ResumenLecturas?>(null) }
    val hora = remember { SimpleDateFormat("dd-MM HH:mm:ss", Locale.getDefault()) }

    LaunchedEffect(vista) {
        while (true) {
            if (vista == "lecturas") {
                lecturas = Sesion.leerLecturas(PUNTOS_CURVA)
                resumen = Sesion.leerResumen()
            } else {
                eventos = Sesion.leerEventos(LIMITE_LISTA * 2)
            }
            delay(REFRESCO_MS)
        }
    }

    LazyColumn(
        modifier.padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            Text("Historial", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(top = 16.dp))
        }
        item {
            Text(
                "Guardado en SQLite en este teléfono: sigue aquí al cerrar y abrir la app.",
                style = MaterialTheme.typography.bodySmall,
                color = c.onSurfaceVariant,
            )
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = vista == "lecturas", onClick = { vista = "lecturas" }, label = { Text("Lecturas") })
                FilterChip(selected = vista == "eventos", onClick = { vista = "eventos" }, label = { Text("Eventos") })
            }
        }

        if (vista == "lecturas") {
            item {
                Tarjeta {
                    Etiqueta("Resumen de todas las lecturas")
                    val r = resumen
                    if (r == null || r.total == 0) {
                        Text(
                            "Sin lecturas todavía. Se guardan en el teléfono Panel (o en Simulación) mientras llegan datos del Nodo.",
                            style = MaterialTheme.typography.bodySmall,
                            color = c.onSurfaceVariant,
                        )
                    } else {
                        Fila("Lecturas guardadas", r.total.toString())
                        Fila("Nivel mínimo / máximo", "${r.nivelMin} % / ${r.nivelMax} %")
                        Fila("Nivel promedio", String.format(Locale.US, "%.1f %%", r.nivelPromedio ?: 0.0))
                    }
                }
            }
            if (lecturas.size >= 2) {
                item {
                    Tarjeta {
                        Etiqueta("Curva de nivel (últimas ${lecturas.size})")
                        CurvaNivel(lecturas.asReversed())
                        Text(
                            "Línea roja: ${Reglas.NIVEL_MIN_SECO} % (marcha en seco).",
                            style = MaterialTheme.typography.bodySmall,
                            color = c.onSurfaceVariant,
                        )
                    }
                }
            }
            if (lecturas.isNotEmpty()) {
                item { Etiqueta("Últimas $LIMITE_LISTA lecturas") }
                items(lecturas.take(LIMITE_LISTA)) { l ->
                    FilaLectura(hora.format(Date(l.momento)), l)
                    HorizontalDivider(color = c.surfaceVariant)
                }
            }
        } else {
            if (eventos.isEmpty()) {
                item { Text("Sin eventos guardados.", color = c.onSurfaceVariant) }
            } else {
                items(eventos) { e ->
                    LineaRegistro(
                        EntradaRegistro(
                            hora.format(Date(e.momento)), e.origen, e.texto,
                            runCatching { TipoRegistro.valueOf(e.tipo) }.getOrDefault(TipoRegistro.INFO),
                        ),
                    )
                }
            }
        }

        if (onVolver != null) {
            item {
                OutlinedButton(onClick = onVolver, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                    Text("Volver")
                }
            }
        }
        item { Text("", modifier = Modifier.padding(bottom = 16.dp)) }
    }
}

/** El historial como pantalla propia, abierta desde la pantalla de conexión. */
@Composable
fun PantallaHistorial(onVolver: () -> Unit) {
    BackHandler(onBack = onVolver)
    Scaffold(containerColor = MaterialTheme.colorScheme.background) { relleno ->
        PanelHistorial(Modifier.padding(relleno), onVolver)
    }
}

@Composable
private fun FilaLectura(hora: String, l: Lectura) {
    val c = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(hora, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, color = c.onSurfaceVariant)
        Text(
            "${l.nivel} %",
            style = MaterialTheme.typography.bodyMedium,
            fontFamily = FontFamily.Monospace,
            color = if (l.nivel < Reglas.NIVEL_MIN_SECO) c.error else c.onSurface,
        )
        Text(
            buildString {
                append(if (l.bomba) "Bomba ON" else "Bomba OFF")
                append(if (l.manual) " · MANUAL" else " · AUTO")
                if (l.failsafe) append(" · FS")
            },
            style = MaterialTheme.typography.bodySmall,
            color = c.onSurfaceVariant,
        )
    }
}

/** Curva del nivel (0–100 %) de izquierda (más antigua) a derecha (más reciente). */
@Composable
private fun CurvaNivel(puntos: List<Lectura>) {
    val c = MaterialTheme.colorScheme
    val linea = c.primary
    val limite = c.error
    val rejilla = c.surfaceVariant
    Canvas(Modifier.fillMaxWidth().height(140.dp)) {
        val w = size.width
        val h = size.height
        fun y(nivel: Int) = h - h * nivel.coerceIn(0, 100) / 100f

        for (p in listOf(0, 50, 100)) {
            drawLine(rejilla, Offset(0f, y(p)), Offset(w, y(p)), strokeWidth = 1.dp.toPx())
        }
        drawLine(
            limite, Offset(0f, y(Reglas.NIVEL_MIN_SECO)), Offset(w, y(Reglas.NIVEL_MIN_SECO)),
            strokeWidth = 1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 8f)),
        )
        val paso = w / (puntos.size - 1)
        val camino = Path()
        puntos.forEachIndexed { i, l ->
            val x = i * paso
            if (i == 0) camino.moveTo(x, y(l.nivel)) else camino.lineTo(x, y(l.nivel))
        }
        drawPath(camino, linea, style = Stroke(width = 2.5.dp.toPx()))
    }
}
