package cl.inacap.acuaiot.protocolo

import org.junit.Assert.assertEquals
import org.junit.Test

class ProtocoloPlacaTest {

    private fun linea(cuerpo: String) =
        "\$$cuerpo*" + Protocolo.checksum(cuerpo).toString(16).uppercase().padStart(2, '0')

    private fun placa(cuerpo: String) = ProtocoloPlaca.decodificar(linea(cuerpo))
    private fun v(t: Trama) = Resultado.Valida(t)
    private fun e01(seq: Int?) = Resultado.Invalida(CodigoError.E01, seq)

    @Test
    fun `entiende las mismas tramas validas que el decodificador estricto`() {
        val tramas = listOf(
            Trama.Hb(5), Trama.Hb(0), Trama.Hb(65535),
            Trama.Cmd(1, Comandos.UON, 50), Trama.Cmd(2, Comandos.AUTO, 1), Trama.Cmd(3, Comandos.BOMBA, 0),
            Trama.Ack(7), Trama.Ack(8, CodigoError.E05),
            Trama.Data(12, 55, true, false, 70, 40, false),
            Trama.Data(65535, 100, true, true, 95, 90, true),
        )
        for (t in tramas) {
            assertEquals(v(t), ProtocoloPlaca.decodificar(Protocolo.codificar(t)))
        }
    }

    // ------------------------------------------------ strtok se salta los campos vacios

    @Test
    fun `como strtok se salta los campos vacios`() {
        assertEquals(v(Trama.Hb(5)), placa("HB,,5"))
        assertEquals(v(Trama.Hb(5)), placa(",HB,5"))
        assertEquals(v(Trama.Hb(5)), placa("HB,5,"))
        assertEquals(v(Trama.Hb(5)), placa(",,HB,,,5,,"))
        assertEquals(v(Trama.Cmd(5, Comandos.UON, 50)), placa("CMD,,5,,UON,,50,"))
    }

    @Test
    fun `el decodificador estricto de la app rechaza lo que las placas aceptan`() {
        assertEquals(e01(null), Protocolo.decodificar(linea("HB,,5")))
        assertEquals(e01(5), Protocolo.decodificar(linea("HB,5,")))
    }

    @Test
    fun `acepta bytes que no son ASCII y el comando queda como desconocido`() {
        assertEquals(v(Trama.Cmd(5, "?", 1)), placa("CMD,5,\u00e9X,1"))
        assertEquals(e01(null), Protocolo.decodificar(linea("CMD,5,\u00e9X,1")))
    }

    // ------------------------------------------------ errores que las placas tambien dan

    @Test
    fun `un latido con un campo de mas es E01 con su seq`() {
        assertEquals(e01(5), placa("HB,5,1"))
    }

    @Test
    fun `un comando incompleto o con campos de mas es E01 con su seq`() {
        assertEquals(e01(5), placa("CMD,5"))
        assertEquals(e01(5), placa("CMD,5,UON"))
        assertEquals(e01(5), placa("CMD,5,UON,50,1"))
        assertEquals(e01(5), placa("CMD,5,UON,abc"))
        assertEquals(e01(5), placa("CMD,5,UON,-5"))
        assertEquals(e01(5), placa("CMD,5,UON,5.5"))
        assertEquals(e01(5), placa("CMD,5,UON,123456"))
    }

    @Test
    fun `un tipo desconocido es E01 con su seq`() {
        assertEquals(e01(9), placa("FOO,9"))
    }

    @Test
    fun `un seq ilegible o fuera de rango es E01 sin seq`() {
        for (c in listOf("HB", "HB,abc", "HB,-1", "HB,65536", "HB,123456", ",,,")) {
            assertEquals(e01(null), placa(c))
        }
    }

    @Test
    fun `el checksum y los delimitadores se exigen igual que en las placas`() {
        for (l in listOf("", "HB,5*13", "\$HB,5", "\$HB,5#13", "\$HB,5*14", "\$HB,5*ZZ", "\$A*41")) {
            assertEquals(e01(null), ProtocoloPlaca.decodificar(l))
        }
        assertEquals(v(Trama.Hb(5)), ProtocoloPlaca.decodificar("\$HB,5*13\r\n"))
    }

    @Test
    fun `un cuerpo de 64 caracteres o mas se rechaza`() {
        assertEquals(v(Trama.Hb(5)), placa("HB,5" + ",".repeat(59)))      // 63: pasa
        assertEquals(e01(null), placa("HB,5" + ",".repeat(60)))           // 64: no
    }

    // ------------------------------------------------ lo que lee el Nodo 2

    @Test
    fun `DATA acepta campos de mas y trata los bits como atoi`() {
        assertEquals(
            v(Trama.Data(3, 55, true, false, 70, 40, false)),
            placa("DATA,3,55,2,0,70,40,0,9,9"),
        )
    }

    @Test
    fun `DATA incompleta o con valores imposibles se descarta`() {
        assertEquals(e01(1), placa("DATA,1,55,1,0,70,40"))
        assertEquals(e01(1), placa("DATA,1,150,1,0,70,40,0"))
        assertEquals(e01(1), placa("DATA,1,abc,1,0,70,40,0"))
    }

    @Test
    fun `ACK acepta lo que sobre tras OK y exige un codigo conocido en los errores`() {
        assertEquals(v(Trama.Ack(3)), placa("ACK,3,OK,E01"))
        assertEquals(v(Trama.Ack(3)), placa("ACK,3,OK,xyz"))
        assertEquals(v(Trama.Ack(3, CodigoError.E03)), placa("ACK,3,ERR,E03"))
        assertEquals(e01(3), placa("ACK,3,ERR"))
        assertEquals(e01(3), placa("ACK,3,ERR,E99"))
        assertEquals(e01(3), placa("ACK,3"))
    }
}
