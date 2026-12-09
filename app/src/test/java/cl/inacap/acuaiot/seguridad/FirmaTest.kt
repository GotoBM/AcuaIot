package cl.inacap.acuaiot.seguridad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FirmaTest {

    @Test
    fun `HMAC-SHA256 coincide con el vector de prueba del RFC 4231`() {
        // RFC 4231, caso 2: el mismo resultado que da mbedTLS en el ESP32.
        assertEquals(
            "5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843",
            Firma.hmacHex("Jefe".toByteArray(), "what do ya want for nothing?"),
        )
    }

    @Test
    fun `verifica una firma correcta, tambien en mayusculas`() {
        val clave = "clave-de-prueba".toByteArray()
        val f = Firma.hmacHex(clave, "CMD;1;\$HB,1*48")
        assertTrue(Firma.verificar(clave, "CMD;1;\$HB,1*48", f))
        assertTrue(Firma.verificar(clave, "CMD;1;\$HB,1*48", f.uppercase()))
    }

    @Test
    fun `rechaza firma de otro mensaje, de otra clave, cortada o vacia`() {
        val clave = "clave-de-prueba".toByteArray()
        val f = Firma.hmacHex(clave, "CMD;1;x")
        assertFalse(Firma.verificar(clave, "CMD;2;x", f))
        assertFalse(Firma.verificar("otra-clave-xyz".toByteArray(), "CMD;1;x", f))
        assertFalse(Firma.verificar(clave, "CMD;1;x", f.dropLast(1)))
        assertFalse(Firma.verificar(clave, "CMD;1;x", ""))
    }

    @Test
    fun `una firma de lectura no sirve como firma de comando`() {
        val clave = "clave-de-prueba".toByteArray()
        val trama = "\$DATA,1,50,0,0,70,40,0*00"
        val deLectura = Firma.hmacHex(clave, Firma.mensajeLectura("00112233445566778899aabbccddeeff", trama))
        assertFalse(Firma.verificar(clave, Firma.mensajeComando(1, trama), deLectura))
    }

    @Test
    fun `una lectura firmada para un desafio no vale para otro`() {
        val clave = "clave-de-prueba".toByteArray()
        val trama = "\$DATA,1,50,0,0,70,40,0*00"
        val f = Firma.hmacHex(clave, Firma.mensajeLectura("aaaaaaaaaaaaaaaa", trama))
        assertTrue(Firma.verificar(clave, Firma.mensajeLectura("aaaaaaaaaaaaaaaa", trama), f))
        assertFalse(Firma.verificar(clave, Firma.mensajeLectura("bbbbbbbbbbbbbbbb", trama), f))
    }

    @Test
    fun `valida el largo y los caracteres de la clave`() {
        assertTrue(Firma.claveValida("acuaiot-demo-2026"))
        assertFalse(Firma.claveValida("corta"))
        assertFalse(Firma.claveValida("con espacio adentro"))
        assertFalse(Firma.claveValida("x".repeat(65)))
    }
}
