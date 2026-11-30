package cl.inacap.acuaiot.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import cl.inacap.acuaiot.Sesion
import cl.inacap.acuaiot.seguridad.Autenticador
import cl.inacap.acuaiot.seguridad.Motivo
import cl.inacap.acuaiot.seguridad.ResultadoAuth
import kotlinx.coroutines.launch

/** Inicio de sesión y creación de cuenta. La verificación real vive en Autenticador/Sesion. */
@Composable
fun PantallaLogin(onIngreso: () -> Unit) {
    var crear by rememberSaveable { mutableStateOf(false) }
    var usuario by rememberSaveable { mutableStateOf("") }
    // Las contraseñas no se guardan al rotar la pantalla (remember, no rememberSaveable).
    var clave by remember { mutableStateOf("") }
    var repetir by remember { mutableStateOf("") }
    var mostrar by remember { mutableStateOf(false) }
    var mensaje by remember { mutableStateOf<String?>(null) }
    var ocupado by remember { mutableStateOf(false) }
    val alcance = rememberCoroutineScope()
    val c = MaterialTheme.colorScheme

    fun enviar() {
        if (ocupado) return
        if (usuario.isBlank() || clave.isEmpty()) {
            mensaje = "Escribe tu usuario y tu contraseña."
            return
        }
        if (crear && clave != repetir) {
            mensaje = "Las contraseñas no coinciden."
            return
        }
        ocupado = true
        mensaje = null
        val nombre = usuario
        val arreglo = clave.toCharArray()
        alcance.launch {
            val r = if (crear) Sesion.crearCuenta(nombre, arreglo) else Sesion.iniciarSesion(nombre, arreglo)
            ocupado = false
            when (r) {
                is ResultadoAuth.Exito -> {
                    clave = ""
                    repetir = ""
                    onIngreso()
                }
                is ResultadoAuth.Rechazo -> mensaje = textoRechazo(r)
            }
        }
    }

    Scaffold(containerColor = c.background) { relleno ->
        Column(
            Modifier.padding(relleno).verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("AcuaIoT", style = MaterialTheme.typography.headlineMedium)
                Insignia("IoT", c.primary)
            }
            Text(
                "Monitoreo y control de una bomba en un estanque acuapónico.",
                style = MaterialTheme.typography.bodyMedium,
                color = c.onSurfaceVariant,
            )

            Tarjeta {
                Etiqueta(if (crear) "Crear cuenta" else "Iniciar sesión")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = !crear,
                        onClick = { crear = false; mensaje = null },
                        enabled = !ocupado,
                        label = { Text("Ingresar") },
                    )
                    FilterChip(
                        selected = crear,
                        onClick = { crear = true; mensaje = null },
                        enabled = !ocupado,
                        label = { Text("Crear cuenta") },
                    )
                }

                OutlinedTextField(
                    value = usuario,
                    onValueChange = { usuario = it },
                    label = { Text("Usuario") },
                    singleLine = true,
                    enabled = !ocupado,
                    modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                )
                OutlinedTextField(
                    value = clave,
                    onValueChange = { clave = it },
                    label = { Text("Contraseña") },
                    singleLine = true,
                    enabled = !ocupado,
                    modifier = Modifier.fillMaxWidth(),
                    visualTransformation = if (mostrar) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = if (crear) ImeAction.Next else ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { enviar() }),
                    trailingIcon = {
                        TextButton(onClick = { mostrar = !mostrar }) { Text(if (mostrar) "Ocultar" else "Mostrar") }
                    },
                )
                if (crear) {
                    OutlinedTextField(
                        value = repetir,
                        onValueChange = { repetir = it },
                        label = { Text("Repetir contraseña") },
                        singleLine = true,
                        enabled = !ocupado,
                        modifier = Modifier.fillMaxWidth(),
                        visualTransformation = if (mostrar) VisualTransformation.None else PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { enviar() }),
                    )
                    Text(
                        "Usuario: ${Autenticador.NOMBRE_MIN} a ${Autenticador.NOMBRE_MAX} caracteres (letras, números, punto, guion o guion bajo). " +
                            "Contraseña: al menos ${Autenticador.CLAVE_MIN} caracteres.",
                        style = MaterialTheme.typography.bodySmall,
                        color = c.onSurfaceVariant,
                    )
                }

                mensaje?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = c.error) }

                Button(
                    onClick = { enviar() },
                    enabled = !ocupado,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(if (ocupado) "Verificando…" else if (crear) "CREAR CUENTA" else "INGRESAR") }
            }

            Tarjeta {
                Etiqueta("Acceso y seguridad")
                Text(
                    "El primer usuario creado es operador (puede enviar comandos); los siguientes son observadores (solo monitorean).",
                    style = MaterialTheme.typography.bodySmall,
                    color = c.onSurfaceVariant,
                )
                Text(
                    "La contraseña nunca se guarda: se almacena un resumen PBKDF2 con sal. " +
                        "Tras ${Autenticador.MAX_INTENTOS} intentos fallidos el usuario se bloquea " +
                        "${Autenticador.BLOQUEO_MS / 1000} s. La verificación demora un instante a propósito.",
                    style = MaterialTheme.typography.bodySmall,
                    color = c.onSurfaceVariant,
                )
            }
        }
    }
}

private fun textoRechazo(r: ResultadoAuth.Rechazo): String = when (r.motivo) {
    Motivo.USUARIO_INVALIDO ->
        "Usuario no válido: ${Autenticador.NOMBRE_MIN} a ${Autenticador.NOMBRE_MAX} caracteres con letras, números, punto, guion o guion bajo."
    Motivo.CLAVE_CORTA -> "La contraseña debe tener al menos ${Autenticador.CLAVE_MIN} caracteres."
    Motivo.CLAVE_LARGA -> "La contraseña es demasiado larga (máximo ${Autenticador.CLAVE_MAX} caracteres)."
    Motivo.USUARIO_EXISTENTE -> "Ese usuario ya existe."
    Motivo.CREDENCIALES_INCORRECTAS ->
        "Usuario o contraseña incorrectos. Intentos restantes: ${r.intentosRestantes}."
    Motivo.BLOQUEADO -> "Demasiados intentos fallidos. Espera ${r.segundosEspera} s e inténtalo de nuevo."
    Motivo.ERROR_INTERNO -> "No se pudo acceder a la base de datos."
}
