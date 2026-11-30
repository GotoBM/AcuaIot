package cl.inacap.acuaiot.panel

import cl.inacap.acuaiot.protocolo.Comandos

/** Lo que resulta de interpretar una línea escrita en la consola. */
sealed interface AccionConsola {
    /** `ON <n>`, `OFF <n>`, `BOMBA <n>` o `AUTO`: se envía como comando CMD. */
    data class Comando(val nombre: String, val valor: Int) : AccionConsola

    /** `RAW <texto>`: se envía tal cual, sin checksum ni nada. */
    data class Crudo(val texto: String) : AccionConsola

    data object Ayuda : AccionConsola
    data object NoReconocido : AccionConsola
    data object Vacia : AccionConsola
}

/**
 * La consola del Nodo 2 (nodo2_control.ino), con las mismas reglas:
 *  - Comandos `ON <n>`, `OFF <n>`, `BOMBA <0|1>`, `AUTO`, `RAW <texto>`, `AYUDA`.
 *  - No valida rangos: la autoridad es el Nodo 1, así `ON 999` sirve para provocar E03.
 *  - El argumento son solo dígitos (1 a 5). Las mayúsculas y minúsculas dan lo mismo,
 *    salvo el texto de RAW, que se envía tal cual.
 *  - La línea tiene un máximo de 39 caracteres (el buffer del .ino).
 */
object ConsolaNodo2 {
    const val AYUDA = "Comandos: ON <n> | OFF <n> | BOMBA <0|1> | AUTO | RAW <texto> | AYUDA"
    const val LARGO_MAX = 39

    fun interpretar(entrada: String): AccionConsola {
        val linea = entrada.filter { it != '\n' && it != '\r' }.take(LARGO_MAX)
        if (linea.isEmpty()) return AccionConsola.Vacia

        // strncasecmp(linea, "RAW ", 4): se mira antes de partir la línea, sin recortar espacios.
        if (linea.length >= 4 && linea.substring(0, 4).equals("RAW ", ignoreCase = true)) {
            return AccionConsola.Crudo(linea.substring(4))
        }

        val partes = linea.split(' ').filter { it.isNotEmpty() }      // strtok(linea, " ")
        val cmd = partes.getOrNull(0)?.uppercase() ?: return AccionConsola.Vacia
        val arg = partes.getOrNull(1)

        return when {
            cmd == "AUTO" -> AccionConsola.Comando(Comandos.AUTO, 1)
            cmd == "AYUDA" -> AccionConsola.Ayuda
            cmd == "ON" && soloDigitos(arg) -> AccionConsola.Comando(Comandos.UON, arg!!.toInt())
            cmd == "OFF" && soloDigitos(arg) -> AccionConsola.Comando(Comandos.UOFF, arg!!.toInt())
            cmd == "BOMBA" && soloDigitos(arg) -> AccionConsola.Comando(Comandos.BOMBA, arg!!.toInt())
            else -> AccionConsola.NoReconocido
        }
    }

    private fun soloDigitos(s: String?): Boolean =
        s != null && s.isNotEmpty() && s.length <= 5 && s.all { it in '0'..'9' }
}
