package cl.inacap.acuaiot.protocolo

/**
 * Análisis de tramas idéntico al de los .ino de EVA1 (perfil "Placas").
 *
 * [Protocolo.decodificar] es más estricto que las placas. Este objeto replica a las placas:
 *  - `strtok(",")` se salta los campos vacíos: `HB,,5`, `,HB,5` y `HB,5,` son un latido válido.
 *  - No exige ASCII: cualquier byte puede ir dentro del cuerpo.
 *  - Nodo 1: un HB con un campo de más, o un CMD con campos de menos o de más, es E01 con su seq.
 *  - Nodo 2: lee 7 campos tras DATA y los demás sobran; un ACK acepta cualquier cosa tras `OK`.
 *
 * Los mismos métodos sirven a los dos lados (Nodo y Panel), como el decodificador estricto.
 * Límites (casos que los .ino nunca generan): la app necesita enteros para mostrar un DATA,
 * así que un DATA con campos no numéricos o fuera de 0..100 se descarta en vez de imprimirse
 * tal cual, y un ACK de error con un código que no sea E01..E05 también se descarta.
 */
object ProtocoloPlaca {

    fun decodificar(entrada: String): Resultado {
        val linea = entrada.trimEnd('\r', '\n')
        val cuerpo = extraerCuerpo(linea) ?: return Resultado.Invalida(CodigoError.E01, null)

        val t = tokens(cuerpo)
        val tipo = t.getOrNull(0)
        val seq = t.getOrNull(1)?.let { entero(it) }?.takeIf { it <= Protocolo.SEQ_MAX }
        if (tipo == null || seq == null) return Resultado.Invalida(CodigoError.E01, null)

        return when (tipo) {
            "HB" ->
                if (t.size > 2) Resultado.Invalida(CodigoError.E01, seq) else Resultado.Valida(Trama.Hb(seq))
            "CMD" -> decodificarCmd(t, seq)
            "DATA" -> decodificarData(t, seq)
            "ACK" -> decodificarAck(t, seq)
            else -> Resultado.Invalida(CodigoError.E01, seq)
        }
    }

    // ------------------------------------------------------------ privado

    /** Igual que `extraerCuerpo` del firmware: sin comprobar ASCII. */
    private fun extraerCuerpo(linea: String): String? {
        val n = linea.length
        if (n < 6 || linea[0] != '$' || linea[n - 3] != '*') return null
        val h = digitoHex(linea[n - 2])
        val l = digitoHex(linea[n - 1])
        if (h < 0 || l < 0) return null
        val cuerpo = linea.substring(1, n - 3)
        if (Protocolo.checksum(cuerpo) != ((h shl 4) or l)) return null
        if (n - 4 >= Protocolo.LARGO_MAX) return null
        return cuerpo
    }

    /** `strtok(cuerpo, ",")`: separa por comas y descarta los campos vacíos. */
    private fun tokens(cuerpo: String): List<String> = cuerpo.split(',').filter { it.isNotEmpty() }

    private fun decodificarCmd(t: List<String>, seq: Int): Resultado {
        val cmd = t.getOrNull(2)
        val sVal = t.getOrNull(3)
        val extra = t.getOrNull(4)
        val valor = sVal?.let { entero(it) }
        if (cmd == null || sVal == null || extra != null || valor == null) {
            return Resultado.Invalida(CodigoError.E01, seq)
        }
        // Un nombre con bytes no imprimibles no coincide con ningún comando: el Nodo responde E02.
        val nombre = if (cmd.all { it.code in 32..126 }) cmd else "?"
        return Resultado.Valida(Trama.Cmd(seq, nombre, valor))
    }

    private fun decodificarData(t: List<String>, seq: Int): Resultado {
        if (t.size < 8) return Resultado.Invalida(CodigoError.E01, seq)   // "DATA incompleta"
        val nivel = entero(t[2])
        val uon = entero(t[5])
        val uoff = entero(t[6])
        if (nivel == null || uon == null || uoff == null || nivel > 100 || uon > 100 || uoff > 100) {
            return Resultado.Invalida(CodigoError.E01, seq)
        }
        return Resultado.Valida(
            Trama.Data(seq, nivel, atoi(t[3]) != 0, atoi(t[4]) != 0, uon, uoff, atoi(t[7]) != 0),
        )
    }

    private fun decodificarAck(t: List<String>, seq: Int): Resultado {
        val estado = t.getOrNull(2) ?: return Resultado.Invalida(CodigoError.E01, seq)
        if (estado == "OK") return Resultado.Valida(Trama.Ack(seq))
        val error = t.getOrNull(3)?.let { CodigoError.desdeTexto(it) }
            ?: return Resultado.Invalida(CodigoError.E01, seq)
        return Resultado.Valida(Trama.Ack(seq, error))
    }

    /** Solo dígitos, de 1 a 5 caracteres (igual que `parseEntero` del firmware). */
    private fun entero(s: String): Int? =
        if (s.isEmpty() || s.length > 5 || !s.all { it in '0'..'9' }) null else s.toInt()

    /** Como `atoi` de C: toma los dígitos iniciales (con signo opcional); sin dígitos vale 0. */
    private fun atoi(s: String): Int {
        var i = 0
        while (i < s.length && s[i] == ' ') i++
        var negativo = false
        if (i < s.length && (s[i] == '+' || s[i] == '-')) {
            negativo = s[i] == '-'
            i++
        }
        var v = 0L
        while (i < s.length && s[i] in '0'..'9' && v < 1_000_000L) {
            v = v * 10 + (s[i] - '0')
            i++
        }
        return (if (negativo) -v else v).toInt()
    }

    private fun digitoHex(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'A'..'F' -> c - 'A' + 10
        in 'a'..'f' -> c - 'a' + 10
        else -> -1
    }
}
