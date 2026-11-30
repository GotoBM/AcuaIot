package cl.inacap.acuaiot.enlace

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayInputStream

class LectorLineasTest {
    private fun lector(texto: String, maximo: Int = 512) =
        LectorLineas(ByteArrayInputStream(texto.toByteArray(Charsets.ISO_8859_1)), maximo)

    @Test
    fun `separa lineas por salto de linea`() {
        val l = lector("uno\ndos\ntres\n")
        assertEquals("uno", l.leer())
        assertEquals("dos", l.leer())
        assertEquals("tres", l.leer())
        assertNull(l.leer())
    }

    @Test
    fun `acepta fin de linea de Windows`() {
        val l = lector("uno\r\ndos\r\n")
        assertEquals("uno", l.leer())
        assertEquals("dos", l.leer())
    }

    @Test
    fun `ignora las lineas vacias`() {
        val l = lector("\n\nuno\n\r\n\ndos\n")
        assertEquals("uno", l.leer())
        assertEquals("dos", l.leer())
        assertNull(l.leer())
    }

    @Test
    fun `una linea incompleta al final del flujo se descarta`() {
        val l = lector("uno\nincompleta")
        assertEquals("uno", l.leer())
        assertNull(l.leer())
    }

    @Test
    fun `una linea que excede el maximo se descarta entera y se sigue leyendo`() {
        val l = lector("a".repeat(100) + "\nok\n" + "b".repeat(11) + "\nfin\n", maximo = 10)
        assertEquals("ok", l.leer())
        assertEquals("fin", l.leer())
        assertNull(l.leer())
        assertEquals(2, l.descartadas)
    }

    @Test
    fun `una linea del largo exacto del maximo se acepta`() {
        val l = lector("a".repeat(10) + "\n", maximo = 10)
        assertEquals("a".repeat(10), l.leer())
        assertEquals(0, l.descartadas)
    }

    @Test
    fun `un flujo vacio termina de inmediato`() {
        assertNull(lector("").leer())
    }

    @Test
    fun `los bytes altos no rompen la lectura`() {
        val bytes = byteArrayOf(0xFF.toByte(), 0x80.toByte(), 'x'.code.toByte(), '\n'.code.toByte())
        val l = LectorLineas(ByteArrayInputStream(bytes))
        assertEquals(3, l.leer()!!.length)
    }
}
