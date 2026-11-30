package cl.inacap.acuaiot.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import cl.inacap.acuaiot.EntradaRegistro
import cl.inacap.acuaiot.Sesion
import cl.inacap.acuaiot.panel.EstadoPanel
import cl.inacap.acuaiot.protocolo.Comandos
import cl.inacap.acuaiot.protocolo.Reglas
import cl.inacap.acuaiot.protocolo.Trama
import kotlin.math.roundToInt

@Composable
fun PanelDashboard(modifier: Modifier = Modifier) {
    val estado by Sesion.panel.collectAsState()
    val registro by Sesion.registro.collectAsState()
    val cortado by Sesion.enlaceCortado.collectAsState()
    val e = estado
    val data = e?.data
    val c = MaterialTheme.colorScheme

    Column(
        modifier.verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("AcuaIoT", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            if (e?.enlaceOk == true) Insignia("ONLINE", c.primary) else Insignia("SIN ENLACE", c.error)
        }

        if (e == null || data == null) {
            Tarjeta {
                Text("Esperando datos del Nodo…")
                Text(
                    "El Nodo envía una lectura cada 1 s.",
                    style = MaterialTheme.typography.bodySmall,
                    color = c.onSurfaceVariant,
                )
            }
        } else {
            TarjetaNivel(data)
            TarjetaBomba(e, data)
        }

        TarjetaEventos(registro)
        if (Sesion.esSimulacion) TarjetaSimulador(cortado)
    }
}

@Composable
private fun TarjetaNivel(d: Trama.Data) {
    val c = MaterialTheme.colorScheme
    Tarjeta {
        Etiqueta("Nivel del estanque")
        Row(verticalAlignment = Alignment.Bottom) {
            Text("${d.nivel}", style = MaterialTheme.typography.displayLarge, color = if (d.nivel < Reglas.NIVEL_MIN_SECO) c.error else c.primary)
            Text(" %", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(bottom = 10.dp))
        }
        BarraNivel(d.nivel, d.uon, d.uoff)
        Text(
            "La bomba enciende con ≥ ${d.uon} % y apaga con ≤ ${d.uoff} %.",
            style = MaterialTheme.typography.bodySmall,
            color = c.onSurfaceVariant,
        )
        if (d.nivel < Reglas.NIVEL_MIN_SECO) {
            Insignia("NIVEL CRÍTICO · marcha en seco", c.error)
        }
    }
}

@Composable
private fun TarjetaBomba(e: EstadoPanel, d: Trama.Data) {
    val c = MaterialTheme.colorScheme
    val puede = Sesion.puedeControlar && e.enlaceOk
    val sinAgua = d.nivel < Reglas.NIVEL_MIN_SECO

    Tarjeta {
        Etiqueta("Bomba")
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (d.bomba) "BOMBA ACTIVA" else "BOMBA DETENIDA",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = if (d.bomba) c.secondary else c.onSurface,
                modifier = Modifier.weight(1f),
            )
            Insignia(if (d.manual) "MANUAL" else "AUTO", if (d.manual) c.secondary else c.primary)
        }

        if (d.failsafe) {
            Insignia("FAIL-SAFE · el Nodo volvió a AUTO con ${Reglas.UON_DEF}/${Reglas.UOFF_DEF}", c.error)
        }
        if (d.manual) {
            val s = ((e.manualRestanteMsEstimado ?: 0L) + 999L) / 1000L
            Text("Vuelve a AUTO en $s s (estimado).", style = MaterialTheme.typography.bodySmall, color = c.secondary)
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = !d.manual,
                onClick = { if (d.manual) Sesion.enviarComando(Comandos.AUTO, 1) },
                enabled = puede,
                label = { Text("AUTOMÁTICO") },
            )
            FilterChip(selected = d.manual, onClick = {}, label = { Text("MANUAL") })
        }

        Button(
            onClick = { Sesion.enviarComando(Comandos.BOMBA, if (d.bomba) 0 else 1) },
            enabled = puede && (d.bomba || !sinAgua),
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(
                containerColor = if (d.bomba) c.error else c.primary,
                contentColor = if (d.bomba) c.onError else c.onPrimary,
            ),
        ) { Text(if (d.bomba) "DETENER BOMBA" else "ENCENDER BOMBA") }

        Text(
            "Forzar la bomba activa el modo MANUAL; caduca solo a los ${Reglas.T_MANUAL_MAX_MS / 1000} s.",
            style = MaterialTheme.typography.bodySmall,
            color = c.onSurfaceVariant,
        )
        if (!d.bomba && sinAgua) {
            Text(
                "Bloqueado: nivel bajo ${Reglas.NIVEL_MIN_SECO} % (protección de marcha en seco).",
                style = MaterialTheme.typography.bodySmall,
                color = c.error,
            )
        }
        if (!Sesion.puedeControlar) {
            Text(
                "Tu rol es observador: puedes monitorear, pero no enviar comandos.",
                style = MaterialTheme.typography.bodySmall,
                color = c.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun TarjetaEventos(registro: List<EntradaRegistro>) {
    Tarjeta {
        Etiqueta("Últimos eventos")
        if (registro.isEmpty()) {
            Text("Sin eventos todavía.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            registro.take(4).forEach { LineaRegistro(it) }
        }
    }
}

@Composable
private fun TarjetaSimulador(cortado: Boolean) {
    val c = MaterialTheme.colorScheme
    var nivelSim by remember { mutableFloatStateOf((Sesion.nodo.value?.nivel ?: 50).toFloat()) }
    Tarjeta {
        Etiqueta("Simulador del Nodo")
        Text("Nivel simulado: ${nivelSim.roundToInt()} %")
        Slider(
            value = nivelSim,
            onValueChange = {
                nivelSim = it
                Sesion.fijarNivelSimulado(it.roundToInt())
            },
            valueRange = 0f..100f,
        )
        OutlinedButton(
            onClick = { if (cortado) Sesion.restablecerEnlaceSimulado() else Sesion.cortarEnlaceSimulado() },
            modifier = Modifier.fillMaxWidth(),
        ) { Text(if (cortado) "Restablecer enlace" else "Cortar enlace") }
        Text(
            "Con el enlace cortado, a los ${Reglas.T_FAILSAFE_MS / 1000} s el Nodo entra en fail-safe " +
                "y a los 20 s el Panel declara el enlace perdido.",
            style = MaterialTheme.typography.bodySmall,
            color = c.onSurfaceVariant,
        )
    }
}
