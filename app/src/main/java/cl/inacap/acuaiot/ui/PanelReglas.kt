package cl.inacap.acuaiot.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import cl.inacap.acuaiot.Sesion
import cl.inacap.acuaiot.protocolo.Comandos
import cl.inacap.acuaiot.protocolo.Reglas
import kotlin.math.roundToInt

@Composable
fun PanelReglas(modifier: Modifier = Modifier) {
    val estado by Sesion.panel.collectAsState()
    val data = estado?.data
    val c = MaterialTheme.colorScheme
    val puede = Sesion.puedeControlar && estado?.enlaceOk == true

    val uonActual = data?.uon ?: Reglas.UON_DEF
    val uoffActual = data?.uoff ?: Reglas.UOFF_DEF
    // El borrador se reinicia cuando cambian los umbrales reales del Nodo (p. ej. tras un fail-safe).
    var uon by remember(uonActual) { mutableFloatStateOf(uonActual.toFloat()) }
    var uoff by remember(uoffActual) { mutableFloatStateOf(uoffActual.toFloat()) }
    val nuevoOn = uon.roundToInt()
    val nuevoOff = uoff.roundToInt()
    val valido = nuevoOn in Reglas.UON_MIN..Reglas.UON_MAX &&
        nuevoOff in Reglas.UOFF_MIN..Reglas.UOFF_MAX &&
        nuevoOn - nuevoOff >= Reglas.GAP_MIN
    val hayCambios = nuevoOn != uonActual || nuevoOff != uoffActual

    Column(
        modifier.verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("Reglas", style = MaterialTheme.typography.headlineSmall)

        Tarjeta {
            Etiqueta("Umbrales por nivel")
            Text("Arranque (UON): $nuevoOn %", color = c.secondary)
            Slider(
                value = uon,
                onValueChange = { uon = it },
                valueRange = Reglas.UON_MIN.toFloat()..Reglas.UON_MAX.toFloat(),
                enabled = puede,
            )
            Text("Parada (UOFF): $nuevoOff %")
            Slider(
                value = uoff,
                onValueChange = { uoff = it },
                valueRange = Reglas.UOFF_MIN.toFloat()..Reglas.UOFF_MAX.toFloat(),
                enabled = puede,
            )
            BarraNivel(nivel = data?.nivel ?: 0, uon = nuevoOn, uoff = nuevoOff)
            Text(
                "Actuales en el Nodo: ON $uonActual % / OFF $uoffActual %.  " +
                    "Separación mínima: ${Reglas.GAP_MIN} puntos.",
                style = MaterialTheme.typography.bodySmall,
                color = c.onSurfaceVariant,
            )
            if (!valido) {
                Text(
                    "Valores no válidos: UON ${Reglas.UON_MIN}-${Reglas.UON_MAX}, " +
                        "UOFF ${Reglas.UOFF_MIN}-${Reglas.UOFF_MAX} y UON al menos ${Reglas.GAP_MIN} sobre UOFF.",
                    style = MaterialTheme.typography.bodySmall,
                    color = c.error,
                )
            }
            Button(
                onClick = {
                    // Para que el Nodo nunca vea una combinación inválida: si UON sube se envía
                    // primero UON; si baja, primero UOFF. Solo se envía lo que cambió.
                    val orden = if (nuevoOn >= uonActual) {
                        listOf(Comandos.UON to nuevoOn, Comandos.UOFF to nuevoOff)
                    } else {
                        listOf(Comandos.UOFF to nuevoOff, Comandos.UON to nuevoOn)
                    }
                    for ((nombre, valor) in orden) {
                        val actual = if (nombre == Comandos.UON) uonActual else uoffActual
                        if (valor != actual) Sesion.enviarComando(nombre, valor)
                    }
                },
                enabled = puede && valido && hayCambios,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("GUARDAR Y ENVIAR AL NODO") }
            if (!Sesion.puedeControlar) {
                Text(
                    "Tu rol es observador: puedes ver las reglas, pero no cambiarlas.",
                    style = MaterialTheme.typography.bodySmall,
                    color = c.onSurfaceVariant,
                )
            }
        }

        Tarjeta {
            Etiqueta("Salvaguardas (fijas en el Nodo)")
            Fila("Marcha en seco", "nivel < ${Reglas.NIVEL_MIN_SECO} %")
            Text(
                "La bomba nunca opera bajo ese nivel, ni siquiera con una orden manual (error E05).",
                style = MaterialTheme.typography.bodySmall,
                color = c.onSurfaceVariant,
            )
            Fila("Manual máximo", "${Reglas.T_MANUAL_MAX_MS / 1000} s")
            Fila("Fail-safe", "${Reglas.T_FAILSAFE_MS / 1000} s sin tramas válidas")
            Fila("Latido del Panel", "cada ${Reglas.T_LATIDO_MS / 1000} s")
            Text(
                "En fail-safe el Nodo cancela el modo manual, restaura ${Reglas.UON_DEF}/${Reglas.UOFF_DEF} " +
                    "y vuelve a AUTO local.",
                style = MaterialTheme.typography.bodySmall,
                color = c.onSurfaceVariant,
            )
        }
    }
}
