package cl.inacap.acuaiot.seguridad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CriptoTest {

    private fun hex(b: ByteArray) = b.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

    // Vectores calculados con otra implementación (hashlib de Python).
    @Test
    fun `PBKDF2 SHA256 coincide con los vectores de referencia`() {
        val sal = "salt".toByteArray()
        assertEquals(
            "120fb6cffcf8b32c43e7225256c4f837a86548c92ccc35480805987cb70be17b",
            hex(Cripto.hash("password".toCharArray(), sal, 1)),
        )
        assertEquals(
            "ae4d0c95af6b46d32d0adff928f06dd02a303f8ef3c251dfd6e2d85a95474c43",
            hex(Cripto.hash("password".toCharArray(), sal, 2)),
        )
        assertEquals(
            "632c2812e46d4604102ba7618e9d6d7d2f8128f6266b4a03264d2a0460b7dcb3",
            hex(Cripto.hash("password".toCharArray(), sal, 1000)),
        )
    }

    @Test
    fun `el resumen mide 32 bytes y es repetible con la misma sal`() {
        val sal = Cripto.nuevaSal()
        val a = Cripto.hash("clave-segura-1".toCharArray(), sal, 1_000)
        val b = Cripto.hash("clave-segura-1".toCharArray(), sal, 1_000)
        assertEquals(32, a.size)
        assertTrue(a.contentEquals(b))
    }

    @Test
    fun `otra sal otra clave u otras iteraciones dan otro resumen`() {
        val sal = Cripto.nuevaSal()
        val base = Cripto.hash("clave-segura-1".toCharArray(), sal, 1_000)
        assertFalse(base.contentEquals(Cripto.hash("clave-segura-1".toCharArray(), Cripto.nuevaSal(), 1_000)))
        assertFalse(base.contentEquals(Cripto.hash("clave-segura-2".toCharArray(), sal, 1_000)))
        assertFalse(base.contentEquals(Cripto.hash("clave-segura-1".toCharArray(), sal, 2_000)))
    }

    @Test
    fun `verificar acepta la clave correcta y rechaza las demas`() {
        val sal = Cripto.nuevaSal()
        val h = Cripto.hash("clave-segura-1".toCharArray(), sal, 1_000)
        assertTrue(Cripto.verificar("clave-segura-1".toCharArray(), sal, h, 1_000))
        assertFalse(Cripto.verificar("clave-segura-2".toCharArray(), sal, h, 1_000))
        assertFalse(Cripto.verificar("".toCharArray(), sal, h, 1_000))
    }

    @Test
    fun `la sal mide 16 bytes y es distinta cada vez`() {
        val a = Cripto.nuevaSal()
        val b = Cripto.nuevaSal()
        assertEquals(16, a.size)
        assertFalse(a.contentEquals(b))
    }

    // ------------------------------------------------ AES-GCM del enlace

    private val clave = Cripto.claveDesdeCodigo("123456", 1_000)
    private val trama = "\$DATA,12,55,1,0,70,40,0*0D"

    @Test
    fun `cifrar y descifrar devuelven el texto original`() {
        assertEquals(trama, Cripto.descifrar(Cripto.cifrar(trama, clave), clave))
    }

    @Test
    fun `cada cifrado usa un IV distinto aunque el texto sea el mismo`() {
        assertFalse(Cripto.cifrar(trama, clave) == Cripto.cifrar(trama, clave))
    }

    @Test
    fun `el texto cifrado no contiene el original`() {
        assertFalse(Cripto.cifrar(trama, clave).contains("DATA"))
    }

    @Test
    fun `una clave distinta no puede descifrar`() {
        val otra = Cripto.claveDesdeCodigo("654321", 1_000)
        assertNull(Cripto.descifrar(Cripto.cifrar(trama, clave), otra))
    }

    @Test
    fun `un mensaje alterado se rechaza`() {
        val bytes = java.util.Base64.getDecoder().decode(Cripto.cifrar(trama, clave))
        for (posicion in listOf(0, 11, 12, bytes.size - 1)) {      // IV, datos y etiqueta
            val alterado = bytes.copyOf()
            alterado[posicion] = (alterado[posicion].toInt() xor 1).toByte()
            val linea = java.util.Base64.getEncoder().encodeToString(alterado)
            assertNull(Cripto.descifrar(linea, clave))
        }
    }

    @Test
    fun `datos asociados distintos no descifran`() {
        val sobre = Cripto.cifrar(trama, clave, "N>P".toByteArray())
        assertEquals(trama, Cripto.descifrar(sobre, clave, "N>P".toByteArray()))
        assertNull(Cripto.descifrar(sobre, clave, "P>N".toByteArray()))
        assertNull(Cripto.descifrar(sobre, clave))
    }

    @Test
    fun `la basura y las entradas vacias devuelven null sin lanzar excepcion`() {
        for (basura in listOf("", "abc", "!!!!", "AAAA", "A".repeat(1000), "====", "\u0000\u0001")) {
            assertNull(Cripto.descifrar(basura, clave))
        }
    }

    @Test
    fun `la clave derivada mide 32 bytes y depende del codigo`() {
        val a = Cripto.claveDesdeCodigo("123456", 1_000)
        assertEquals(32, a.encoded.size)
        assertTrue(a.encoded.contentEquals(Cripto.claveDesdeCodigo("123456", 1_000).encoded))
        assertFalse(a.encoded.contentEquals(Cripto.claveDesdeCodigo("123457", 1_000).encoded))
    }

    @Test
    fun `el codigo de vinculacion son exactamente 6 digitos ASCII`() {
        assertTrue(Cripto.codigoValido("123456"))
        assertTrue(Cripto.codigoValido("000000"))
        for (malo in listOf("", "12345", "1234567", "12345a", "12 456", "١٢٣٤٥٦")) {
            assertFalse(Cripto.codigoValido(malo))
        }
    }
}
