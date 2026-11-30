package cl.inacap.acuaiot.seguridad

import cl.inacap.acuaiot.datos.RepositorioUsuarios
import cl.inacap.acuaiot.datos.Usuario
import java.util.Locale

enum class Motivo {
    USUARIO_INVALIDO,
    CLAVE_CORTA,
    CLAVE_LARGA,
    USUARIO_EXISTENTE,
    CREDENCIALES_INCORRECTAS,
    BLOQUEADO,
    ERROR_INTERNO,
}

sealed interface ResultadoAuth {
    data class Exito(val usuario: String, val rol: String) : ResultadoAuth

    data class Rechazo(
        val motivo: Motivo,
        /** Solo con BLOQUEADO: segundos que faltan para poder reintentar. */
        val segundosEspera: Int = 0,
        /** Solo con CREDENCIALES_INCORRECTAS: intentos que quedan antes del bloqueo. */
        val intentosRestantes: Int = 0,
    ) : ResultadoAuth
}

/**
 * Registro e inicio de sesión. Kotlin puro: el reloj y el repositorio se inyectan.
 *
 *  - El primer usuario registrado es operador; los siguientes, observadores.
 *  - Los nombres se normalizan (sin espacios en los bordes, en minúsculas).
 *  - Tras [MAX_INTENTOS] fallos seguidos de un mismo usuario, ese usuario queda bloqueado
 *    [BLOQUEO_MS]. El estado vive aquí, no en la pantalla: no se reinicia al rotar el teléfono.
 *  - Un usuario que no existe recibe la misma respuesta (y el mismo trabajo de cálculo)
 *    que una contraseña equivocada, para no revelar qué usuarios existen.
 *  - Los arreglos de contraseña recibidos se borran (se llenan de ceros) al terminar.
 */
class Autenticador(
    private val repo: RepositorioUsuarios,
    private val reloj: () -> Long,
    private val iteraciones: Int = Cripto.ITERACIONES,
) {
    companion object {
        const val MAX_INTENTOS = 5
        const val BLOQUEO_MS = 30_000L
        const val CLAVE_MIN = 8
        const val CLAVE_MAX = 128
        const val NOMBRE_MIN = 3
        const val NOMBRE_MAX = 20

        private val NOMBRE_VALIDO = Regex("[a-z0-9._-]{$NOMBRE_MIN,$NOMBRE_MAX}")
        private val SAL_FALSA = ByteArray(Cripto.BYTES_SAL) { 7 }
    }

    private val fallos = HashMap<String, Int>()
    private val bloqueadoHasta = HashMap<String, Long>()

    @Synchronized
    fun registrar(usuario: String, clave: CharArray): ResultadoAuth {
        try {
            val nombre = normalizar(usuario)
            if (!NOMBRE_VALIDO.matches(nombre)) return ResultadoAuth.Rechazo(Motivo.USUARIO_INVALIDO)
            if (clave.size < CLAVE_MIN) return ResultadoAuth.Rechazo(Motivo.CLAVE_CORTA)
            if (clave.size > CLAVE_MAX) return ResultadoAuth.Rechazo(Motivo.CLAVE_LARGA)
            if (repo.buscar(nombre) != null) return ResultadoAuth.Rechazo(Motivo.USUARIO_EXISTENTE)

            val rol = if (repo.hayUsuarios()) Roles.OBSERVADOR else Roles.OPERADOR
            val sal = Cripto.nuevaSal()
            val nuevo = Usuario(nombre, sal, Cripto.hash(clave, sal, iteraciones), rol, iteraciones)
            return if (repo.insertar(nuevo)) {
                ResultadoAuth.Exito(nombre, rol)
            } else {
                ResultadoAuth.Rechazo(Motivo.USUARIO_EXISTENTE)
            }
        } finally {
            clave.fill('\u0000')
        }
    }

    @Synchronized
    fun autenticar(usuario: String, clave: CharArray): ResultadoAuth {
        try {
            val nombre = normalizar(usuario)
            val ahora = reloj()

            val hasta = bloqueadoHasta[nombre]
            if (hasta != null) {
                if (ahora < hasta) {
                    return ResultadoAuth.Rechazo(Motivo.BLOQUEADO, segundosEspera = segundos(hasta - ahora))
                }
                bloqueadoHasta.remove(nombre)     // el bloqueo terminó: se parte de cero
                fallos.remove(nombre)
            }

            val guardado = repo.buscar(nombre)
            val correcto = if (guardado != null) {
                Cripto.verificar(clave, guardado.sal, guardado.hash, guardado.iteraciones)
            } else {
                Cripto.hash(clave, SAL_FALSA, iteraciones)   // mismo costo que con un usuario real
                false
            }

            if (correcto && guardado != null) {
                fallos.remove(nombre)
                return ResultadoAuth.Exito(guardado.nombre, guardado.rol)
            }

            val n = (fallos[nombre] ?: 0) + 1
            if (n >= MAX_INTENTOS) {
                fallos.remove(nombre)
                bloqueadoHasta[nombre] = ahora + BLOQUEO_MS
                return ResultadoAuth.Rechazo(Motivo.BLOQUEADO, segundosEspera = segundos(BLOQUEO_MS))
            }
            fallos[nombre] = n
            return ResultadoAuth.Rechazo(
                Motivo.CREDENCIALES_INCORRECTAS,
                intentosRestantes = MAX_INTENTOS - n,
            )
        } finally {
            clave.fill('\u0000')
        }
    }

    private fun normalizar(usuario: String) = usuario.trim().lowercase(Locale.ROOT)

    /** Redondea hacia arriba: 1 ms restante se muestra como 1 s. */
    private fun segundos(ms: Long) = ((ms + 999) / 1000).toInt()
}
