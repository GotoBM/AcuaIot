package cl.inacap.acuaiot.protocolo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtocoloTest {

    // Arma "$cuerpo*CS" con checksum correcto, para probar cuerpos mal formados.
    private fun linea(cuerpo: String): String =
        "\$$cuerpo*" + Protocolo.checksum(cuerpo).toString(16).uppercase().padStart(2, '0')

    private fun valida(t: Trama) = Resultado.Valida(t)
    private fun e01(seq: Int?) = Resultado.Invalida(CodigoError.E01, seq)

    // ------------------------------------------------ checksum y codificación
    // Los valores esperados se calcularon aparte (XOR a mano y con un script),
    // no con el mismo código que se prueba.

    @Test
    fun `checksum XOR de HB 5 es 13 hex`() {
        assertEquals(0x13, Protocolo.checksum("HB,5"))
    }

    @Test
    fun `codifica latido`() {
        assertEquals("\$HB,5*13", Protocolo.codificar(Trama.Hb(5)))
    }

    @Test
    fun `codifica ACK OK`() {
        assertEquals("\$ACK,7,OK*7A", Protocolo.codificar(Trama.Ack(7)))
    }

    @Test
    fun `codifica comando UON`() {
        assertEquals("\$CMD,1,UON,50*06", Protocolo.codificar(Trama.Cmd(1, Comandos.UON, 50)))
    }

    @Test
    fun `codifica DATA`() {
        val t = Trama.Data(12, 55, bomba = true, manual = false, uon = 70, uoff = 40, failsafe = false)
        assertEquals("\$DATA,12,55,1,0,70,40,0*0D", Protocolo.codificar(t))
    }

    @Test
    fun `cuerpo de ACK con error`() {
        assertEquals("ACK,3,ERR,E05", Trama.Ack(3, CodigoError.E05).aCuerpo())
    }

    @Test
    fun `la DATA mas larga posible cabe en una linea`() {
        val t = Trama.Data(65535, 100, bomba = true, manual = true, uon = 100, uoff = 100, failsafe = true)
        assertTrue(Protocolo.codificar(t).length < Protocolo.LARGO_MAX)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `no se puede crear una trama con seq fuera de rango`() {
        Trama.Hb(65536)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `no se puede crear DATA con nivel sobre 100`() {
        Trama.Data(1, 101, bomba = false, manual = false, uon = 70, uoff = 40, failsafe = false)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `no se puede crear un comando con coma en el nombre`() {
        Trama.Cmd(1, "UO,N", 5)
    }

    // ------------------------------------------------ decodificación válida

    @Test
    fun `decodifica latido`() {
        assertEquals(valida(Trama.Hb(5)), Protocolo.decodificar("\$HB,5*13"))
    }

    @Test
    fun `decodifica ACK OK y ACK con error`() {
        assertEquals(valida(Trama.Ack(7)), Protocolo.decodificar("\$ACK,7,OK*7A"))
        assertEquals(
            valida(Trama.Ack(9, CodigoError.E03)),
            Protocolo.decodificar(linea("ACK,9,ERR,E03")),
        )
    }

    @Test
    fun `decodifica comando`() {
        assertEquals(
            valida(Trama.Cmd(1, Comandos.UON, 50)),
            Protocolo.decodificar("\$CMD,1,UON,50*06"),
        )
    }

    @Test
    fun `decodifica DATA`() {
        val esperado = Trama.Data(12, 55, bomba = true, manual = false, uon = 70, uoff = 40, failsafe = false)
        assertEquals(valida(esperado), Protocolo.decodificar("\$DATA,12,55,1,0,70,40,0*0D"))
    }

    @Test
    fun `ida y vuelta de todas las tramas`() {
        val tramas = listOf(
            Trama.Hb(0),
            Trama.Hb(65535),
            Trama.Ack(1),
            Trama.Ack(2, CodigoError.E04),
            Trama.Cmd(3, Comandos.BOMBA, 1),
            Trama.Cmd(4, Comandos.AUTO, 1),
            Trama.Data(5, 0, bomba = false, manual = false, uon = 70, uoff = 40, failsafe = false),
            Trama.Data(65535, 100, bomba = true, manual = true, uon = 95, uoff = 90, failsafe = true),
        )
        for (t in tramas) {
            assertEquals(valida(t), Protocolo.decodificar(Protocolo.codificar(t)))
        }
    }

    @Test
    fun `acepta hexadecimal en minuscula`() {
        assertEquals(valida(Trama.Ack(7)), Protocolo.decodificar("\$ACK,7,OK*7a"))
    }

    @Test
    fun `ignora el salto de linea final`() {
        assertEquals(valida(Trama.Hb(5)), Protocolo.decodificar("\$HB,5*13\r\n"))
    }

    @Test
    fun `seq 0 es valido y distinto de seq ilegible`() {
        assertEquals(valida(Trama.Hb(0)), Protocolo.decodificar(linea("HB,0")))
    }

    @Test
    fun `acepta ceros a la izquierda como el firmware`() {
        assertEquals(valida(Trama.Hb(7)), Protocolo.decodificar(linea("HB,007")))
    }

    @Test
    fun `un comando desconocido se decodifica para que el Nodo responda E02`() {
        assertEquals(
            valida(Trama.Cmd(5, "XYZ", 1)),
            Protocolo.decodificar(linea("CMD,5,XYZ,1")),
        )
    }

    // ------------------------------------------------ rechazo: seq ilegible (E01, seq null)

    @Test
    fun `rechaza linea vacia o sin delimitadores`() {
        assertEquals(e01(null), Protocolo.decodificar(""))
        assertEquals(e01(null), Protocolo.decodificar("HB,5*13"))      // falta $
        assertEquals(e01(null), Protocolo.decodificar("\$HB,5"))       // falta *CS
        assertEquals(e01(null), Protocolo.decodificar("\$HB,5#13"))    // falta *
    }

    @Test
    fun `rechaza checksum incorrecto o hexadecimal invalido`() {
        assertEquals(e01(null), Protocolo.decodificar("\$HB,5*14"))
        assertEquals(e01(null), Protocolo.decodificar("\$HB,5*ZZ"))
        assertEquals(e01(null), Protocolo.decodificar("\$HB,5*1"))
    }

    @Test
    fun `rechaza trama demasiado corta aunque el checksum calce`() {
        assertEquals(e01(null), Protocolo.decodificar("\$A*41"))
    }

    @Test
    fun `rechaza caracteres fuera de ASCII`() {
        assertEquals(e01(null), Protocolo.decodificar(linea("HB,5,é")))
    }

    @Test
    fun `limite de largo 63 caracteres`() {
        val justo = "CMD,1," + "A".repeat(51) + ",5"       // linea de 63 caracteres
        val pasado = "CMD,1," + "A".repeat(52) + ",5"      // linea de 64 caracteres
        assertEquals(63, linea(justo).length)
        assertEquals(valida(Trama.Cmd(1, "A".repeat(51), 5)), Protocolo.decodificar(linea(justo)))
        assertEquals(e01(null), Protocolo.decodificar(linea(pasado)))
    }

    @Test
    fun `rechaza seq ilegible`() {
        assertEquals(e01(null), Protocolo.decodificar(linea("HB")))
        assertEquals(e01(null), Protocolo.decodificar(linea("HB,")))
        assertEquals(e01(null), Protocolo.decodificar(linea("HB,abc")))
        assertEquals(e01(null), Protocolo.decodificar(linea("HB,-1")))
        assertEquals(e01(null), Protocolo.decodificar(linea("HB,65536")))
        assertEquals(e01(null), Protocolo.decodificar(linea("HB,123456")))
        assertEquals(e01(null), Protocolo.decodificar(linea(",5")))
    }

    // ------------------------------------------------ rechazo con seq legible (E01, seq)

    @Test
    fun `tipo desconocido es E01 con su seq`() {
        assertEquals(e01(9), Protocolo.decodificar(linea("FOO,9")))
    }

    @Test
    fun `latido con campo extra o vacio`() {
        assertEquals(e01(5), Protocolo.decodificar(linea("HB,5,1")))
        assertEquals(e01(5), Protocolo.decodificar(linea("HB,5,")))
    }

    @Test
    fun `comando mal formado`() {
        assertEquals(e01(5), Protocolo.decodificar(linea("CMD,5,UON")))          // sin valor
        assertEquals(e01(5), Protocolo.decodificar(linea("CMD,5,UON,50,1")))     // campo extra
        assertEquals(e01(5), Protocolo.decodificar(linea("CMD,5,,50")))          // nombre vacio
        assertEquals(e01(5), Protocolo.decodificar(linea("CMD,5,UON,abc")))      // no numerico
        assertEquals(e01(5), Protocolo.decodificar(linea("CMD,5,UON,-5")))       // negativo
        assertEquals(e01(5), Protocolo.decodificar(linea("CMD,5,UON,5.5")))      // decimal
        assertEquals(e01(5), Protocolo.decodificar(linea("CMD,5,UON,123456")))   // mas de 5 digitos
    }

    @Test
    fun `DATA mal formada`() {
        assertEquals(e01(1), Protocolo.decodificar(linea("DATA,1,55,1,0,70,40")))       // incompleta
        assertEquals(e01(1), Protocolo.decodificar(linea("DATA,1,55,1,0,70,40,0,9")))   // campo extra
        assertEquals(e01(1), Protocolo.decodificar(linea("DATA,1,101,1,0,70,40,0")))    // nivel > 100
        assertEquals(e01(1), Protocolo.decodificar(linea("DATA,1,55,2,0,70,40,0")))     // bomba no es 0 o 1
        assertEquals(e01(1), Protocolo.decodificar(linea("DATA,1,5x,1,0,70,40,0")))     // no numerico
    }

    @Test
    fun `ACK mal formado`() {
        assertEquals(e01(3), Protocolo.decodificar(linea("ACK,3")))
        assertEquals(e01(3), Protocolo.decodificar(linea("ACK,3,MAL")))
        assertEquals(e01(3), Protocolo.decodificar(linea("ACK,3,ERR")))
        assertEquals(e01(3), Protocolo.decodificar(linea("ACK,3,ERR,E99")))
        assertEquals(e01(3), Protocolo.decodificar(linea("ACK,3,OK,E01")))
    }
}
