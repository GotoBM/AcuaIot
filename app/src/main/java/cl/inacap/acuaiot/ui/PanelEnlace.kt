package cl.inacap.acuaiot.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import cl.inacap.acuaiot.Sesion
import cl.inacap.acuaiot.panel.ConsolaNodo2
import cl.inacap.acuaiot.protocolo.Comandos
import cl.inacap.acuaiot.protocolo.Reglas
import kotlin.math.roundToInt

@Composable
fun PanelEnlace(modifier: Modifier = Modifier, onDesconectar: () -> Unit) {
    val estado by Sesion.panel.collectAsState()
    val transporte by Sesion.estadoEnlace.collectAsState()
    val e = estado
    val c = MaterialTheme.colorScheme

    Column(
        modifier.verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("Enlace", style = MaterialTheme.typography.headlineSmall)

        Tarjeta {
            Etiqueta("Comunicación")
            Fila("Estado", if (e?.enlaceOk == true) "Conectado" else "Sin enlace")
            Fila("Medio", Sesion.medioTexto)
            Fila("Transporte", transporte)
            Fila("Cifrado", Sesion.cifradoTexto)
            Fila("Último dato", e?.msDesdeData?.let { "hace ${it / 1000} s" } ?: "—")
            Fila("Latencia última", e?.ultimaLatenciaMs?.let { "$it ms" } ?: "—")
            Fila("Latencia promedio", e?.latenciaPromedioMs?.let { "$it ms" } ?: "—")
        }

        Tarjeta {
            Etiqueta("Calidad del enlace")
            val pct = ((e?.perdidaPorcentaje ?: 0.0) * 100).roundToInt() / 100.0
            Fila("DATA recibidas", "${e?.dataRecibidas ?: 0}")
            Fila("DATA perdidas (estimadas)", "${e?.dataPerdidas ?: 0}")
            Fila("Pérdida", "$pct %")
            Fila("Tramas inválidas", "${e?.tramasInvalidas ?: 0}")
            Fila("Comando en vuelo", if (e?.comandoEnVuelo == true) "Sí" else "No")
            Fila("Comandos en cola", "${e?.comandosEnCola ?: 0}")
        }

        if (Sesion.puedeControlar) {
            Tarjeta {
                Etiqueta("Modo de pruebas de seguridad")
                Text(
                    "Cada botón envía una trama que el Nodo debe rechazar. El resultado aparece en Historial.",
                    style = MaterialTheme.typography.bodySmall,
                    color = c.onSurfaceVariant,
                )
                BotonPrueba("E01 · checksum incorrecto") { Sesion.enviarCrudo("\$CMD,1,UON,50*00") }
                BotonPrueba("E02 · comando desconocido") { Sesion.enviarComando("XYZ", 1) }
                BotonPrueba("E03 · valor fuera de rango") { Sesion.enviarComando(Comandos.UON, 999) }
                BotonPrueba(
                    if (Sesion.esWifi) "E04 · comando repetido (HTTP 409)" else "E04 · número de secuencia repetido",
                ) {
                    Sesion.enviarDuplicado(Comandos.UON, e?.data?.uon ?: Reglas.UON_DEF)
                }
                if (Sesion.esWifi) {
                    BotonPrueba("E06 · firma alterada (HTTP 401)") {
                        Sesion.enviarFirmaAlterada(Comandos.BOMBA, 0)
                    }
                } else {
                    BotonPrueba("E05 · bomba con nivel < ${Reglas.NIVEL_MIN_SECO} % (baja el simulador)") {
                        Sesion.enviarComando(Comandos.BOMBA, 1)
                    }
                }
            }

            TarjetaConsola()
        }

        OutlinedButton(onClick = onDesconectar, modifier = Modifier.fillMaxWidth()) { Text("Desconectar") }
    }
}

/**
 * La consola del Nodo 2 (nodo2_control.ino): ON, OFF, BOMBA, AUTO, RAW y AYUDA, con las mismas
 * reglas. No valida rangos: lo que se escribe se envía y lo juzga el Nodo. Las respuestas salen
 * en el registro de abajo y en Historial.
 */
@Composable
private fun TarjetaConsola() {
    val registro by Sesion.registro.collectAsState()
    var texto by remember { mutableStateOf("") }
    val c = MaterialTheme.colorScheme

    fun enviar() {
        if (texto.isBlank()) return
        Sesion.enviarConsola(texto)
        texto = ""
    }

    Tarjeta {
        Etiqueta("Consola del Nodo 2")
        Text(
            ConsolaNodo2.AYUDA,
            style = MaterialTheme.typography.bodySmall,
            color = c.onSurfaceVariant,
        )
        OutlinedTextField(
            value = texto,
            onValueChange = { texto = it.take(ConsolaNodo2.LARGO_MAX) },
            label = { Text("Comando") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { enviar() }),
        )
        Button(onClick = { enviar() }, modifier = Modifier.fillMaxWidth()) { Text("ENVIAR") }
        Text(
            "Sin validar: ON 999 o BOMBA 2 los rechaza el Nodo, igual que con las placas. " +
                "RAW envía el texto tal cual (sin checksum).",
            style = MaterialTheme.typography.bodySmall,
            color = c.onSurfaceVariant,
        )
        registro.take(6).forEach { LineaRegistro(it) }
    }
}

@Composable
private fun BotonPrueba(texto: String, alPulsar: () -> Unit) {
    OutlinedButton(onClick = alPulsar, modifier = Modifier.fillMaxWidth()) { Text(texto) }
}
