package cl.inacap.acuaiot.ui

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import cl.inacap.acuaiot.Sesion
import cl.inacap.acuaiot.enlace.equiposEmparejados
import cl.inacap.acuaiot.enlace.etiquetaEquipo
import cl.inacap.acuaiot.enlace.tienePermisoBluetooth
import cl.inacap.acuaiot.protocolo.Perfil
import cl.inacap.acuaiot.enlace.TransporteUrl
import cl.inacap.acuaiot.seguridad.Cripto
import cl.inacap.acuaiot.seguridad.Firma
import cl.inacap.acuaiot.seguridad.Roles

private const val TEXTO_SIN_PERMISO =
    "Falta el permiso de Bluetooth. Concédelo en Ajustes → Apps → AcuaIoT → Permisos → Dispositivos cercanos."

/** Elige rol y medio (simulación o Bluetooth). El Bluetooth pide permiso, código y, en el Panel, el equipo. */
@Composable
fun PantallaConexion(onListo: (String) -> Unit, onCerrarSesion: () -> Unit, onHistorial: () -> Unit) {
    val ctx = LocalContext.current
    val c = MaterialTheme.colorScheme

    var rol by rememberSaveable { mutableStateOf("panel") }
    var medio by rememberSaveable { mutableStateOf("simulacion") }
    var perfilNombre by rememberSaveable { mutableStateOf(Perfil.SEGURO.name) }
    val perfil = Perfil.valueOf(perfilNombre)
    // El código es un secreto: no se guarda al rotar la pantalla (remember, no rememberSaveable).
    var codigo by remember { mutableStateOf("") }
    var mostrarCodigo by remember { mutableStateOf(false) }
    var urlPlaca by rememberSaveable { mutableStateOf("http://192.168.4.1/") }
    // La clave de la placa también es un secreto: no se guarda al rotar.
    var clavePlaca by remember { mutableStateOf("") }
    var mostrarClavePlaca by remember { mutableStateOf(false) }
    var elegido by remember { mutableStateOf<BluetoothDevice?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var permiso by remember { mutableStateOf(tienePermisoBluetooth(ctx)) }
    var refresco by remember { mutableIntStateOf(0) }

    val adaptador: BluetoothAdapter? = remember { ctx.getSystemService(BluetoothManager::class.java)?.adapter }

    val pedirPermiso = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { concedido ->
        permiso = concedido
        error = if (concedido) null else TEXTO_SIN_PERMISO
    }

    val equipos = remember(permiso, refresco, medio) {
        if (medio == "bluetooth" && adaptador != null && permiso) equiposEmparejados(adaptador) else emptyList()
    }

    fun iniciar() {
        error = null
        if (medio == "simulacion") {
            Sesion.iniciarSimulacion(perfil)
            onListo(rol)
            return
        }
        if (medio == "wifi") {
            when {
                !TransporteUrl.urlValida(urlPlaca) ->
                    error = "Escribe la dirección como http://192.168.4.1/ (solo http://, IP o nombre y puerto opcional)."
                !Firma.claveValida(clavePlaca) ->
                    error = "La clave de la placa debe tener entre ${Firma.CLAVE_MIN} y 64 caracteres, sin espacios."
                else -> {
                    Sesion.iniciarWifi(urlPlaca, clavePlaca)
                    clavePlaca = ""
                    onListo("panel")
                }
            }
            return
        }
        when {
            perfil.cifrado && !Cripto.codigoValido(codigo) ->
                error = "El código de vinculación debe tener exactamente 6 dígitos."
            adaptador == null -> error = "Este teléfono no tiene Bluetooth."
            !permiso -> {
                error = TEXTO_SIN_PERMISO
                pedirPermiso.launch(Manifest.permission.BLUETOOTH_CONNECT)
            }
            !adaptador.isEnabled -> error = "Enciende el Bluetooth del teléfono."
            rol == "panel" && elegido == null -> error = "Elige el teléfono que hace de Nodo."
            else -> {
                Sesion.iniciarBluetooth(adaptador, rol == "nodo", codigo, elegido, perfil)
                onListo(rol)
            }
        }
    }

    Scaffold(containerColor = c.background) { relleno ->
        Column(
            Modifier.padding(relleno).verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text("AcuaIoT", style = MaterialTheme.typography.headlineMedium)
            Text(
                "Monitoreo y control de una bomba en un estanque acuapónico.",
                style = MaterialTheme.typography.bodyMedium,
                color = c.onSurfaceVariant,
            )

            Tarjeta {
                Etiqueta("Sesión")
                Fila("Usuario", Sesion.usuario ?: "—")
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Insignia(Sesion.rol.uppercase(), if (Sesion.rol == Roles.OPERADOR) c.primary else c.secondary)
                }
                Text(
                    if (Sesion.puedeControlar) "Como operador puedes monitorear y enviar comandos."
                    else "Como observador puedes monitorear, pero no enviar comandos.",
                    style = MaterialTheme.typography.bodySmall,
                    color = c.onSurfaceVariant,
                )
                OutlinedButton(onClick = onHistorial, modifier = Modifier.fillMaxWidth()) {
                    Text("Ver historial guardado")
                }
                OutlinedButton(onClick = onCerrarSesion, modifier = Modifier.fillMaxWidth()) {
                    Text("Cerrar sesión")
                }
            }

            if (medio != "wifi") Tarjeta {
                Etiqueta("1. Rol de este teléfono")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = rol == "nodo", onClick = { rol = "nodo"; error = null }, label = { Text("Nodo") })
                    FilterChip(selected = rol == "panel", onClick = { rol = "panel"; error = null }, label = { Text("Panel de control") })
                }
                Text(
                    if (rol == "nodo") "Nodo: simula el sensor de nivel y la bomba (el dispositivo de campo)."
                    else "Panel: muestra los datos y envía comandos al Nodo.",
                    style = MaterialTheme.typography.bodySmall,
                    color = c.onSurfaceVariant,
                )
            }

            Tarjeta {
                Etiqueta("2. Medio de conexión")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = medio == "simulacion",
                        onClick = { medio = "simulacion"; error = null },
                        label = { Text("Simulación") },
                    )
                    FilterChip(
                        selected = medio == "bluetooth",
                        onClick = {
                            medio = "bluetooth"
                            error = null
                            if (!permiso) pedirPermiso.launch(Manifest.permission.BLUETOOTH_CONNECT)
                        },
                        label = { Text("Bluetooth") },
                    )
                    FilterChip(
                        selected = medio == "wifi",
                        onClick = { medio = "wifi"; rol = "panel"; error = null },
                        label = { Text("Placa Wi-Fi") },
                    )
                }
                Text(
                    when (medio) {
                        "simulacion" ->
                            "Simulación: este teléfono hace de Nodo y de Panel a la vez, sin Bluetooth. Sirve para probar con un solo equipo."
                        "wifi" ->
                            "Placa Wi-Fi: este teléfono es el Panel y la placa ESP32 es el Nodo. Se comunican por HTTP " +
                                "con comandos firmados (HMAC-SHA256). Ambos en la misma red."
                        else ->
                            "Bluetooth: dos teléfonos, uno como Nodo y otro como Panel. Antes empareja ambos en Ajustes → Bluetooth."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = c.onSurfaceVariant,
                )
            }

            if (medio == "wifi") {
                Tarjeta {
                    Etiqueta("3. Placa ESP32")
                    OutlinedTextField(
                        value = urlPlaca,
                        onValueChange = { urlPlaca = it.trim().take(80) },
                        label = { Text("Dirección de la placa") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    )
                    OutlinedTextField(
                        value = clavePlaca,
                        onValueChange = { clavePlaca = it.take(64) },
                        label = { Text("Clave de la placa") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        visualTransformation = if (mostrarClavePlaca) VisualTransformation.None else PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        trailingIcon = {
                            TextButton(onClick = { mostrarClavePlaca = !mostrarClavePlaca }) {
                                Text(if (mostrarClavePlaca) "Ocultar" else "Mostrar")
                            }
                        },
                    )
                    Text(
                        "La misma clave CLAVE_PLACA del firmware (secretos.h). Con una clave distinta la placa rechaza " +
                            "los comandos (401) y la app descarta las lecturas. Solo se permite HTTP hacia las " +
                            "direcciones de network_security_config.xml (192.168.4.1 y 192.168.4.11).",
                        style = MaterialTheme.typography.bodySmall,
                        color = c.onSurfaceVariant,
                    )
                }
            }

            if (medio != "wifi") Tarjeta {
                Etiqueta("3. Protocolo")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = perfil == Perfil.SEGURO,
                        onClick = { perfilNombre = Perfil.SEGURO.name; error = null },
                        label = { Text("Seguro") },
                    )
                    FilterChip(
                        selected = perfil == Perfil.PLACAS,
                        onClick = { perfilNombre = Perfil.PLACAS.name; error = null },
                        label = { Text("Placas EVA1") },
                    )
                }
                Text(
                    if (perfil == Perfil.SEGURO) {
                        "Seguro: cada mensaje viaja cifrado con AES-256-GCM. Solo funciona entre dos teléfonos con esta app."
                    } else {
                        "Placas EVA1: texto plano, sin cifrar, y el mismo comportamiento que tus .ino " +
                            "(análisis de tramas, filtro del nivel, numeración, líneas largas). " +
                            "El Bluetooth usa el perfil serie estándar, como un HC-05."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = c.onSurfaceVariant,
                )
                Text(
                    "Debe ser el mismo en los dos teléfonos.",
                    style = MaterialTheme.typography.bodySmall,
                    color = c.onSurfaceVariant,
                )
            }

            if (medio == "bluetooth" && perfil.cifrado) {
                Tarjeta {
                    Etiqueta("4. Código de vinculación")
                    OutlinedTextField(
                        value = codigo,
                        onValueChange = { v -> codigo = v.filter { it in '0'..'9' }.take(Cripto.LARGO_CODIGO) },
                        label = { Text("6 dígitos") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        visualTransformation = if (mostrarCodigo) VisualTransformation.None else PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        trailingIcon = {
                            TextButton(onClick = { mostrarCodigo = !mostrarCodigo }) {
                                Text(if (mostrarCodigo) "Ocultar" else "Mostrar")
                            }
                        },
                    )
                    Text(
                        "Escribe el mismo código en los dos teléfonos. De él sale la clave que cifra los mensajes (AES-256-GCM). " +
                            "Con un código distinto se conectan, pero no pasa ningún dato.",
                        style = MaterialTheme.typography.bodySmall,
                        color = c.onSurfaceVariant,
                    )
                }
            }

            if (medio == "bluetooth") {
                Tarjeta {
                    if (rol == "panel") {
                        Etiqueta(if (perfil.cifrado) "5. Teléfono Nodo" else "4. Teléfono Nodo")
                        when {
                            adaptador == null -> Text("Este teléfono no tiene Bluetooth.", color = c.error)
                            !permiso -> {
                                Text(
                                    "Se necesita el permiso de Bluetooth para ver los equipos emparejados.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = c.onSurfaceVariant,
                                )
                                Button(
                                    onClick = { pedirPermiso.launch(Manifest.permission.BLUETOOTH_CONNECT) },
                                    modifier = Modifier.fillMaxWidth(),
                                ) { Text("Conceder permiso") }
                            }
                            equipos.isEmpty() -> Text(
                                "No hay equipos emparejados. Empareja los teléfonos en Ajustes → Bluetooth y toca Actualizar.",
                                style = MaterialTheme.typography.bodySmall,
                                color = c.onSurfaceVariant,
                            )
                            else -> equipos.forEach { d ->
                                FilterChip(
                                    selected = elegido?.address == d.address,
                                    onClick = { elegido = d },
                                    label = { Text(etiquetaEquipo(d)) },
                                )
                            }
                        }
                        OutlinedButton(onClick = { refresco++ }, modifier = Modifier.fillMaxWidth()) {
                            Text("Actualizar lista")
                        }
                        Text(
                            "Inicia primero el Nodo en el otro teléfono y luego el Panel aquí.",
                            style = MaterialTheme.typography.bodySmall,
                            color = c.onSurfaceVariant,
                        )
                    } else {
                        Etiqueta(if (perfil.cifrado) "5. Esperar al Panel" else "4. Esperar al Panel")
                        Text(
                            "Este teléfono esperará la conexión del Panel. Debe estar emparejado con él " +
                                "(Ajustes → Bluetooth). Si el Panel se desconecta, vuelve a esperar.",
                            style = MaterialTheme.typography.bodySmall,
                            color = c.onSurfaceVariant,
                        )
                    }
                }
            }

            error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = c.error) }

            Button(onClick = { iniciar() }, modifier = Modifier.fillMaxWidth()) { Text("Iniciar") }
        }
    }
}
