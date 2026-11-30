package cl.inacap.acuaiot.enlace

import java.io.BufferedInputStream
import java.io.InputStream

/**
 * Lee líneas terminadas en \n de un flujo de bytes, con un largo máximo.
 * Una línea más larga que [maximo] se descarta completa (no se acumula en memoria),
 * así un equipo malicioso no puede llenar la memoria enviando una línea infinita.
 */
class LectorLineas(
    entrada: InputStream,
    private val maximo: Int = 512,
    /** Se invoca al terminar de descartar una línea que excedió [maximo]. */
    private val alExceder: () -> Unit = {},
) {
    private val flujo = BufferedInputStream(entrada)

    /** Cantidad de líneas descartadas por exceder el máximo. */
    @Volatile
    var descartadas = 0
        private set

    /**
     * Devuelve la siguiente línea no vacía (sin \r ni \n), o null cuando el flujo termina.
     * Una línea incompleta al final del flujo se descarta. Lanza IOException si el flujo falla.
     */
    fun leer(): String? {
        val linea = StringBuilder()
        var excedida = false
        while (true) {
            val b = flujo.read()
            if (b < 0) return null
            when (b) {
                '\r'.code -> Unit
                '\n'.code -> {
                    if (excedida) {
                        descartadas++
                        excedida = false
                        linea.setLength(0)
                        alExceder()
                    } else if (linea.isNotEmpty()) {
                        return linea.toString()
                    }
                }
                else -> {
                    if (!excedida) {
                        if (linea.length >= maximo) {
                            excedida = true
                            linea.setLength(0)
                        } else {
                            linea.append(b.toChar())
                        }
                    }
                }
            }
        }
    }
}
