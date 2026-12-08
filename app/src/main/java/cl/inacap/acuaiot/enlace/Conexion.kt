package cl.inacap.acuaiot.enlace

import java.io.InputStream
import java.io.OutputStream

/** Una conexión ya establecida: dos flujos de bytes. Bluetooth y TCP se ven iguales desde aquí. */
interface Conexion {
    val entrada: InputStream
    val salida: OutputStream
    fun cerrar()
}

/** Cómo se consigue una conexión: esperando a que llegue (servidor) o conectándose (cliente). */
interface ProveedorConexion {
    /** Bloquea hasta tener una conexión. Lanza IOException si no se pudo. */
    fun obtener(): Conexion

    /** Aborta cualquier espera en curso. */
    fun cerrar()
}

sealed interface EstadoEnlace {
    val texto: String

    data object Esperando : EstadoEnlace {
        override val texto = "Esperando conexión…"
    }

    data object Conectando : EstadoEnlace {
        override val texto = "Conectando…"
    }

    data object Conectado : EstadoEnlace {
        override val texto = "Conectado"
    }

    data object Desconectado : EstadoEnlace {
        override val texto = "Desconectado"
    }

    /** Cliente con reintento: el próximo intento de conexión será en [enMs]. */
    data class Reintentando(val enMs: Long) : EstadoEnlace {
        override val texto = "Reconectando… (nuevo intento en ${(enMs + 999) / 1000} s)"
    }

    data class Error(val mensaje: String) : EstadoEnlace {
        override val texto = "Error: $mensaje"
    }
}
