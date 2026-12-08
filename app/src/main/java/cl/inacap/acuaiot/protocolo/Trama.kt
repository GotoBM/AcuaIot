package cl.inacap.acuaiot.protocolo

// Protocolo de tramas de EVA1 (ASCII, una trama por línea):  $CUERPO*CS
// Kotlin puro: no usa nada de Android, así que se prueba en el PC.

/** Códigos de error que el Nodo devuelve en `ACK,seq,ERR,Exx` (los mismos del firmware). */
enum class CodigoError(val codigo: String, val descripcion: String) {
    E01("E01", "Formato o checksum inválido"),
    E02("E02", "Comando desconocido"),
    E03("E03", "Valor fuera de rango"),
    E04("E04", "Número de secuencia repetido"),
    E05("E05", "Marcha en seco: nivel demasiado bajo"),

    /** Solo con la placa ESP32 por Wi-Fi (EVA2): la firma HMAC del comando no coincide (HTTP 401). */
    E06("E06", "Firma inválida: comando no autenticado");

    companion object {
        fun desdeTexto(texto: String): CodigoError? = entries.firstOrNull { it.codigo == texto }
    }
}

/** Nombres de los comandos `CMD`. */
object Comandos {
    const val UON = "UON"
    const val UOFF = "UOFF"
    const val BOMBA = "BOMBA"
    const val AUTO = "AUTO"
}

private val Boolean.bit: Int get() = if (this) 1 else 0

private fun esTextoAscii(s: String) = s.all { it.code in 32..126 }

/** Las cuatro tramas del protocolo. [aCuerpo] devuelve el texto sin `$` ni `*CS`. */
sealed interface Trama {
    val seq: Int
    fun aCuerpo(): String

    /** Nodo → Panel, cada 1 s: `DATA,seq,nivel,bomba,modo,uon,uoff,fs` */
    data class Data(
        override val seq: Int,
        val nivel: Int,
        val bomba: Boolean,
        val manual: Boolean,   // modo: false = AUTO, true = MANUAL
        val uon: Int,
        val uoff: Int,
        val failsafe: Boolean,
    ) : Trama {
        init {
            require(seq in 0..Protocolo.SEQ_MAX) { "seq fuera de 0..${Protocolo.SEQ_MAX}" }
            require(nivel in 0..100 && uon in 0..100 && uoff in 0..100) {
                "nivel y umbrales deben estar entre 0 y 100"
            }
        }

        override fun aCuerpo() =
            "DATA,$seq,$nivel,${bomba.bit},${manual.bit},$uon,$uoff,${failsafe.bit}"
    }

    /** Nodo → Panel: `ACK,seq,OK` o `ACK,seq,ERR,Exx`. Con [error] = null es OK. */
    data class Ack(override val seq: Int, val error: CodigoError? = null) : Trama {
        init {
            require(seq in 0..Protocolo.SEQ_MAX) { "seq fuera de 0..${Protocolo.SEQ_MAX}" }
        }

        val ok: Boolean get() = error == null

        override fun aCuerpo() =
            if (error == null) "ACK,$seq,OK" else "ACK,$seq,ERR,${error.codigo}"
    }

    /**
     * Panel → Nodo: `CMD,seq,NOMBRE,valor`.
     * [nombre] es texto libre a propósito: el Nodo responde E02 si no lo conoce,
     * igual que el firmware. Los nombres válidos están en [Comandos].
     */
    data class Cmd(override val seq: Int, val nombre: String, val valor: Int) : Trama {
        init {
            require(seq in 0..Protocolo.SEQ_MAX) { "seq fuera de 0..${Protocolo.SEQ_MAX}" }
            require(nombre.isNotEmpty() && ',' !in nombre && esTextoAscii(nombre)) {
                "nombre de comando inválido"
            }
            require(valor in 0..99_999) { "valor fuera de 0..99999" }
        }

        override fun aCuerpo() = "CMD,$seq,$nombre,$valor"
    }

    /** Panel → Nodo, cada 1 s: `HB,seq` (latido; no se confirma con ACK). */
    data class Hb(override val seq: Int) : Trama {
        init {
            require(seq in 0..Protocolo.SEQ_MAX) { "seq fuera de 0..${Protocolo.SEQ_MAX}" }
        }

        override fun aCuerpo() = "HB,$seq"
    }
}
