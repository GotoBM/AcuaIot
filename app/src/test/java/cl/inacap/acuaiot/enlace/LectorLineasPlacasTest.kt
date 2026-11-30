package cl.inacap.acuaiot.enlace

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayInputStream

class LectorLineasPlacasTest {
    @Test
    fun `avisa cada vez que termina de descartar una linea larga`() {
        var avisos = 0
        val texto = "a".repeat(100) + "\nok\n" + "b".repeat(11) + "\n"
        val l = LectorLineas(ByteArrayInputStream(texto.toByteArray()), maximo = 10) { avisos++ }
        assertEquals("ok", l.leer())
        assertEquals(1, avisos)
        assertEquals(null, l.leer())
        assertEquals(2, avisos)
    }

    @Test
    fun `con el maximo de las placas 63 caracteres pasan y 64 no`() {
        var avisos = 0
        val texto = "A".repeat(63) + "\n" + "B".repeat(64) + "\nOK\n"
        val l = LectorLineas(ByteArrayInputStream(texto.toByteArray()), maximo = 63) { avisos++ }
        assertEquals("A".repeat(63), l.leer())
        assertEquals("OK", l.leer())
        assertEquals(1, avisos)
    }
}
