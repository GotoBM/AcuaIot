package cl.inacap.acuaiot.panel

import cl.inacap.acuaiot.protocolo.Comandos
import org.junit.Assert.assertEquals
import org.junit.Test

class ConsolaNodo2Test {
    private fun c(texto: String) = ConsolaNodo2.interpretar(texto)

    @Test
    fun `ON OFF y BOMBA se convierten en comandos`() {
        assertEquals(AccionConsola.Comando(Comandos.UON, 50), c("ON 50"))
        assertEquals(AccionConsola.Comando(Comandos.UOFF, 40), c("OFF 40"))
        assertEquals(AccionConsola.Comando(Comandos.BOMBA, 1), c("BOMBA 1"))
        assertEquals(AccionConsola.Comando(Comandos.BOMBA, 0), c("BOMBA 0"))
    }

    @Test
    fun `AUTO envia AUTO 1 y ignora el argumento`() {
        assertEquals(AccionConsola.Comando(Comandos.AUTO, 1), c("AUTO"))
        assertEquals(AccionConsola.Comando(Comandos.AUTO, 1), c("auto 7"))
    }

    @Test
    fun `no distingue mayusculas ni espacios de mas`() {
        assertEquals(AccionConsola.Comando(Comandos.UON, 50), c("on 50"))
        assertEquals(AccionConsola.Comando(Comandos.UON, 50), c("  On    50  "))
        assertEquals(AccionConsola.Comando(Comandos.BOMBA, 1), c("Bomba 1"))
    }

    @Test
    fun `no valida rangos porque la autoridad es el Nodo`() {
        assertEquals(AccionConsola.Comando(Comandos.UON, 999), c("ON 999"))
        assertEquals(AccionConsola.Comando(Comandos.UON, 99999), c("ON 99999"))
        assertEquals(AccionConsola.Comando(Comandos.BOMBA, 2), c("BOMBA 2"))
        assertEquals(AccionConsola.Comando(Comandos.UON, 50), c("ON 0050"))
    }

    @Test
    fun `el argumento debe ser de 1 a 5 digitos`() {
        for (malo in listOf("ON", "ON abc", "ON -5", "ON 5.5", "ON 100000", "OFF x", "BOMBA")) {
            assertEquals(AccionConsola.NoReconocido, c(malo))
        }
    }

    @Test
    fun `AYUDA muestra la ayuda`() {
        assertEquals(AccionConsola.Ayuda, c("AYUDA"))
        assertEquals(AccionConsola.Ayuda, c("ayuda"))
    }

    @Test
    fun `RAW envia el resto de la linea tal cual`() {
        assertEquals(AccionConsola.Crudo("\$HB,5*13"), c("RAW \$HB,5*13"))
        assertEquals(AccionConsola.Crudo("hola"), c("raw hola"))
        assertEquals(AccionConsola.Crudo(""), c("RAW "))
        assertEquals(AccionConsola.Crudo("a  b"), c("RAW a  b"))
    }

    @Test
    fun `RAW exige el espacio y no admite espacios antes`() {
        assertEquals(AccionConsola.NoReconocido, c("RAW"))
        assertEquals(AccionConsola.NoReconocido, c(" RAW x"))
    }

    @Test
    fun `lo desconocido y lo vacio`() {
        assertEquals(AccionConsola.NoReconocido, c("xyz"))
        assertEquals(AccionConsola.Vacia, c(""))
        assertEquals(AccionConsola.Vacia, c("\r\n"))
    }

    @Test
    fun `la linea se corta en 39 caracteres como el buffer del Nodo 2`() {
        assertEquals(AccionConsola.Crudo("A".repeat(35)), c("RAW " + "A".repeat(50)))
    }
}
