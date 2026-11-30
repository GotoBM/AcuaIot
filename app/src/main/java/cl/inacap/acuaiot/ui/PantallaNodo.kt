package cl.inacap.acuaiot.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import cl.inacap.acuaiot.Sesion
import kotlin.math.roundToInt

/** El teléfono hace de dispositivo de campo: un sensor de nivel (deslizador) y una bomba. */
@Composable
fun PantallaNodo(onSalir: () -> Unit) {
    if (!Sesion.activa) {
        LaunchedEffect(Unit) { onSalir() }
        return
    }
    val nodo by Sesion.nodo.collectAsState()
    val registro by Sesion.registro.collectAsState()
    val cortado by Sesion.enlaceCortado.collectAsState()
    val estadoEnlace by Sesion.estadoEnlace.collectAsState()
    val c = MaterialTheme.colorScheme
    var nivelSim by remember { mutableFloatStateOf((Sesion.nodo.value?.nivel ?: 50).toFloat()) }

    Scaffold(containerColor = c.background) { relleno ->
        Column(
            Modifier.padding(relleno).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Nodo IoT (simulado)", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                Insignia(etiquetaEstadoEnlace(estadoEnlace), colorEstadoEnlace(estadoEnlace, c))
            }

            if (estadoEnlace.startsWith("Esperando")) {
                Tarjeta {
                    Etiqueta("Esperando al Panel")
                    Text(
                        "En el otro teléfono elige Panel + Bluetooth, escribe el mismo código de vinculación " +
                            "y selecciona este equipo en la lista.",
                        style = MaterialTheme.typography.bodySmall,
                        color = c.onSurfaceVariant,
                    )
                }
            }

            val n = nodo
            if (n == null) {
                Tarjeta { Text("Iniciando…") }
            } else {
                Tarjeta {
                    Etiqueta("Sensor de nivel (reemplaza al potenciómetro)")
                    Text("${nivelSim.roundToInt()} %", style = MaterialTheme.typography.displaySmall, color = c.primary)
                    Slider(
                        value = nivelSim,
                        onValueChange = {
                            nivelSim = it
                            Sesion.fijarNivelSimulado(it.roundToInt())
                        },
                        valueRange = 0f..100f,
                    )
                    BarraNivel(n.nivel, n.uon, n.uoff)
                    Text(
                        "Marca ámbar: enciende con ≥ ${n.uon} %.  Marca gris: apaga con ≤ ${n.uoff} %.",
                        style = MaterialTheme.typography.bodySmall,
                        color = c.onSurfaceVariant,
                    )
                }

                Tarjeta {
                    Etiqueta("Bomba y relé")
                    Text(
                        if (n.bomba) "BOMBA ENCENDIDA" else "BOMBA APAGADA",
                        style = MaterialTheme.typography.titleLarge,
                        color = if (n.bomba) c.secondary else c.onSurface,
                    )
                    Fila("Modo", if (n.manual) "MANUAL" else "AUTOMÁTICO")
                    n.manualRestanteMs?.let { Fila("Vuelve a AUTO en", "${(it + 999) / 1000} s") }
                    Fila("Umbrales", "ON ${n.uon} % / OFF ${n.uoff} %")
                    if (n.failsafe) Insignia("FAIL-SAFE ACTIVO", c.error)
                    if (n.nivel < 10) Insignia("PROTECCIÓN DE MARCHA EN SECO", c.error)
                }
            }

            Tarjeta {
                Etiqueta("Registro del Nodo")
                val propios = registro.filter { it.origen == "Nodo" }
                if (propios.isEmpty()) {
                    Text("Sin eventos todavía.", style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant)
                } else {
                    propios.take(8).forEach { LineaRegistro(it) }
                }
            }

            if (Sesion.esSimulacion) {
                OutlinedButton(
                    onClick = {
                        if (cortado) Sesion.restablecerEnlaceSimulado() else Sesion.cortarEnlaceSimulado()
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(if (cortado) "Restablecer enlace" else "Cortar enlace (probar fail-safe)") }
            }

            OutlinedButton(
                onClick = {
                    Sesion.cerrar()
                    onSalir()
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Desconectar") }
        }
    }
}
