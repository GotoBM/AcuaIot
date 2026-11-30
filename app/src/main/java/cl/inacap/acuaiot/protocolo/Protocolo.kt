package cl.inacap.acuaiot.protocolo

/** Resultado de leer una línea del enlace. */
sealed interface Resultado {
    data class Valida(val trama: Trama) : Resultado

    /**
     * Línea rechazada con [error] (siempre E01 desde el decodificador).
     * [seq] es null si no se pudo leer; el Nodo responde entonces con seq 0, como el firmware.
     * Cuando [seq] no es null, el Nodo debe aplicar primero su regla anti-repetición (E04).
     */
    data class Invalida(val error: CodigoError, val seq: Int?) : Resultado
}

object Protocolo {
    /** Tamaño del buffer del firmware: una línea admite como máximo LARGO_MAX - 1 caracteres. */
    const val LARGO_MAX = 64
    const val SEQ_MAX = 65_535

    /** XOR de todos los caracteres del cuerpo (0..255). */
    fun checksum(cuerpo: String): Int = cuerpo.fold(0) { acc, c -> acc xor c.code } and 0xFF

    /** Arma la línea `$CUERPO*CS` (sin salto de línea; el enlace agrega el `\n`). */
    fun codificar(trama: Trama): String {
        val cuerpo = trama.aCuerpo()
        val cs = checksum(cuerpo).toString(16).uppercase().padStart(2, '0')
        val linea = "\$$cuerpo*$cs"
        require(linea.length < LARGO_MAX) { "trama de ${linea.length} caracteres: excede el máximo" }
        return linea
    }

    /**
     * Lee una línea. Aplica las mismas reglas de formato que el firmware (estructura,
     * checksum, largo, seq numérico 0-65535) y algo más estricto: no acepta campos vacíos
     * ni caracteres fuera de ASCII imprimible.
     * Los rangos de valores (E03), la repetición (E04) y la marcha en seco (E05)
     * los decide el Nodo, no este decodificador.
     */
    fun decodificar(entrada: String): Resultado {
        val linea = entrada.trimEnd('\r', '\n')
        val cuerpo = extraerCuerpo(linea) ?: return Resultado.Invalida(CodigoError.E01, null)

        val campos = cuerpo.split(',')
        val seq = campos.getOrNull(1)?.let { parseEntero(it) }?.takeIf { it <= SEQ_MAX }
        if (campos[0].isEmpty() || seq == null) return Resultado.Invalida(CodigoError.E01, null)

        val trama: Trama? = when (campos[0]) {
            "HB" -> if (campos.size == 2) Trama.Hb(seq) else null
            "CMD" -> decodificarCmd(campos, seq)
            "ACK" -> decodificarAck(campos, seq)
            "DATA" -> decodificarData(campos, seq)
            else -> null
        }
        return if (trama != null) Resultado.Valida(trama) else Resultado.Invalida(CodigoError.E01, seq)
    }

    // ---------------------------------------------------------------- privado

    /** Valida `$...*CS` y devuelve el cuerpo, o null si algo no calza. */
    private fun extraerCuerpo(linea: String): String? {
        val n = linea.length
        if (n < 6 || n >= LARGO_MAX) return null
        if (linea[0] != '$' || linea[n - 3] != '*') return null
        if (linea.any { it.code !in 32..126 }) return null
        val alto = digitoHex(linea[n - 2])
        val bajo = digitoHex(linea[n - 1])
        if (alto < 0 || bajo < 0) return null
        val cuerpo = linea.substring(1, n - 3)
        return if (checksum(cuerpo) == ((alto shl 4) or bajo)) cuerpo else null
    }

    private fun decodificarCmd(campos: List<String>, seq: Int): Trama? {
        if (campos.size != 4) return null
        val nombre = campos[2]
        val valor = parseEntero(campos[3])
        return if (nombre.isEmpty() || valor == null) null else Trama.Cmd(seq, nombre, valor)
    }

    private fun decodificarAck(campos: List<String>, seq: Int): Trama? = when {
        campos.size == 3 && campos[2] == "OK" -> Trama.Ack(seq)
        campos.size == 4 && campos[2] == "ERR" ->
            CodigoError.desdeTexto(campos[3])?.let { Trama.Ack(seq, it) }
        else -> null
    }

    private fun decodificarData(campos: List<String>, seq: Int): Trama? {
        if (campos.size != 8) return null
        val nivel = parseEntero(campos[2]) ?: return null
        val bomba = parseBit(campos[3]) ?: return null
        val modo = parseBit(campos[4]) ?: return null
        val uon = parseEntero(campos[5]) ?: return null
        val uoff = parseEntero(campos[6]) ?: return null
        val fs = parseBit(campos[7]) ?: return null
        if (nivel > 100 || uon > 100 || uoff > 100) return null
        return Trama.Data(seq, nivel, bomba, modo, uon, uoff, fs)
    }

    /** Solo dígitos, de 1 a 5 caracteres (igual que `parseEntero` del firmware). */
    private fun parseEntero(s: String): Int? =
        if (s.isEmpty() || s.length > 5 || !s.all { it in '0'..'9' }) null else s.toInt()

    private fun parseBit(s: String): Boolean? = when (s) {
        "0" -> false
        "1" -> true
        else -> null
    }

    private fun digitoHex(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'A'..'F' -> c - 'A' + 10
        in 'a'..'f' -> c - 'a' + 10
        else -> -1
    }
}
