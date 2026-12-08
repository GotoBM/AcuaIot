package cl.inacap.acuaiot.panel

import cl.inacap.acuaiot.protocolo.CodigoError
import cl.inacap.acuaiot.protocolo.Comandos
import cl.inacap.acuaiot.protocolo.Protocolo
import cl.inacap.acuaiot.protocolo.Trama
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Panel con reloj falso; guarda lo que envía y los eventos que emite. */
private class BancoPanel(seqInicial: Int = 100) {
    var t = 10_000L
    val enviadas = mutableListOf<String>()
    val eventos = mutableListOf<EventoPanel>()
    val panel = PanelCliente({ t }, { enviadas += it }, seqInicial)

    init {
        panel.alEvento = { eventos += it }
    }

    val comandos: List<String> get() = enviadas.filter { it.startsWith("\$CMD") }

    fun avanzar(ms: Long) {
        t += ms
        panel.tick()
    }

    fun recibir(tr: Trama) = panel.procesarLinea(Protocolo.codificar(tr))
}

private fun data(
    seq: Int, nivel: Int = 50, bomba: Boolean = false, manual: Boolean = false,
    uon: Int = 70, uoff: Int = 40, fs: Boolean = false,
) = Trama.Data(seq, nivel, bomba, manual, uon, uoff, fs)

class PanelClienteTest {

    // ------------------------------------------------ latido y seq

    @Test
    fun `el primer latido sale en el primer tick y luego uno por segundo`() {
        val b = BancoPanel(100)
        b.panel.tick()
        assertEquals(listOf(Protocolo.codificar(Trama.Hb(100))), b.enviadas)
        b.avanzar(999)
        assertEquals(1, b.enviadas.size)
        b.avanzar(1)
        assertEquals(Protocolo.codificar(Trama.Hb(101)), b.enviadas[1])
    }

    @Test
    fun `latidos y comandos comparten un solo contador de seq`() {
        val b = BancoPanel(100)
        b.panel.tick()                                   // HB 100
        b.panel.enviarComando(Comandos.UON, 80)          // CMD 101
        b.recibir(Trama.Ack(101))
        b.avanzar(1_000)                                 // HB 102
        assertEquals(
            listOf(
                Protocolo.codificar(Trama.Hb(100)),
                Protocolo.codificar(Trama.Cmd(101, Comandos.UON, 80)),
                Protocolo.codificar(Trama.Hb(102)),
            ),
            b.enviadas,
        )
    }

    @Test
    fun `el seq da la vuelta de 65535 a 1 y nunca usa 0`() {
        val b = BancoPanel(65_535)
        b.panel.tick()
        b.avanzar(1_000)
        assertEquals(Protocolo.codificar(Trama.Hb(65_535)), b.enviadas[0])
        assertEquals(Protocolo.codificar(Trama.Hb(1)), b.enviadas[1])
    }

    @Test(expected = IllegalArgumentException::class)
    fun `el seq inicial 0 no es valido`() {
        PanelCliente({ 0L }, { }, 0)
    }

    // ------------------------------------------------ comandos y ACK

    @Test
    fun `un comando aceptado informa la latencia`() {
        val b = BancoPanel()
        val res = mutableListOf<ResultadoComando>()
        b.panel.enviarComando(Comandos.UON, 80) { res += it }
        assertEquals(listOf(Protocolo.codificar(Trama.Cmd(100, Comandos.UON, 80))), b.enviadas)
        assertTrue(b.panel.estado().comandoEnVuelo)

        b.t += 30
        b.recibir(Trama.Ack(100))
        assertEquals(listOf<ResultadoComando>(ResultadoComando.Aceptado(30)), res)
        assertFalse(b.panel.estado().comandoEnVuelo)
        assertTrue(
            EventoPanel.ComandoTerminado(100, Comandos.UON, 80, ResultadoComando.Aceptado(30)) in b.eventos,
        )
    }

    @Test
    fun `un comando rechazado informa el codigo de error`() {
        val b = BancoPanel()
        val res = mutableListOf<ResultadoComando>()
        b.panel.enviarComando(Comandos.UON, 999) { res += it }
        b.t += 10
        b.recibir(Trama.Ack(100, CodigoError.E03))
        assertEquals(listOf<ResultadoComando>(ResultadoComando.Rechazado(CodigoError.E03, 10)), res)
    }

    @Test
    fun `solo hay un comando en vuelo y los demas esperan su turno`() {
        val b = BancoPanel()
        b.panel.enviarComando(Comandos.UON, 80)
        b.panel.enviarComando(Comandos.UOFF, 60)
        b.panel.enviarComando(Comandos.BOMBA, 1)
        assertEquals(1, b.comandos.size)
        assertEquals(2, b.panel.estado().comandosEnCola)

        b.recibir(Trama.Ack(100))
        assertEquals(2, b.comandos.size)
        b.recibir(Trama.Ack(101))
        assertEquals(
            listOf(
                Protocolo.codificar(Trama.Cmd(100, Comandos.UON, 80)),
                Protocolo.codificar(Trama.Cmd(101, Comandos.UOFF, 60)),
                Protocolo.codificar(Trama.Cmd(102, Comandos.BOMBA, 1)),
            ),
            b.comandos,
        )
    }

    @Test
    fun `sin ACK el comando vence a los 2 s y sigue el siguiente`() {
        val b = BancoPanel()
        val res = mutableListOf<ResultadoComando>()
        b.panel.enviarComando(Comandos.UON, 80) { res += it }
        b.panel.enviarComando(Comandos.UOFF, 60) { res += it }

        b.avanzar(2_000)
        assertTrue(res.isEmpty())                         // exactamente 2 s: todavia no
        b.avanzar(1)
        assertEquals(listOf<ResultadoComando>(ResultadoComando.SinRespuesta), res)
        assertEquals(2, b.comandos.size)                  // el segundo ya salio
    }

    @Test
    fun `un ACK tardio despues del vencimiento queda como no solicitado`() {
        val b = BancoPanel()
        b.panel.enviarComando(Comandos.UON, 80)
        b.avanzar(2_001)
        b.recibir(Trama.Ack(100))
        assertTrue(EventoPanel.AckNoSolicitado(Trama.Ack(100)) in b.eventos)
    }

    @Test
    fun `un ACK con otro seq no cierra el comando en espera`() {
        val b = BancoPanel()
        b.panel.enviarComando(Comandos.UON, 80)
        b.recibir(Trama.Ack(555))
        assertTrue(EventoPanel.AckNoSolicitado(Trama.Ack(555)) in b.eventos)
        assertTrue(b.panel.estado().comandoEnVuelo)
    }

    @Test
    fun `el ACK generico 0 E01 no se confunde con un comando`() {
        val b = BancoPanel()
        b.panel.enviarComando(Comandos.UON, 80)
        b.recibir(Trama.Ack(0, CodigoError.E01))
        assertTrue(EventoPanel.AckNoSolicitado(Trama.Ack(0, CodigoError.E01)) in b.eventos)
        assertTrue(b.panel.estado().comandoEnVuelo)
    }

    @Test
    fun `la cola tiene un limite de 8 comandos esperando`() {
        val b = BancoPanel()
        val res = mutableListOf<ResultadoComando>()
        repeat(10) { b.panel.enviarComando(Comandos.UON, 80) { r -> res += r } }
        assertEquals(listOf<ResultadoComando>(ResultadoComando.ColaLlena), res)   // solo el decimo
        assertEquals(8, b.panel.estado().comandosEnCola)
    }

    @Test
    fun `cerrar deja el comando en vuelo sin respuesta y cancela los que esperaban`() {
        val b = BancoPanel()
        val res = mutableListOf<ResultadoComando>()
        b.panel.enviarComando(Comandos.UON, 80) { res += it }
        b.panel.enviarComando(Comandos.UOFF, 60) { res += it }
        b.panel.enviarComando(Comandos.BOMBA, 1) { res += it }

        b.panel.cerrar()
        assertEquals(
            listOf(ResultadoComando.SinRespuesta, ResultadoComando.Cancelado, ResultadoComando.Cancelado),
            res,
        )
        val enviadas = b.enviadas.size
        b.avanzar(5_000)
        b.panel.enviarComando(Comandos.UON, 80) { res += it }
        assertEquals(ResultadoComando.Cancelado, res.last())
        assertEquals(enviadas, b.enviadas.size)           // no sale nada mas
    }

    @Test(expected = IllegalArgumentException::class)
    fun `no se puede enviar un comando con coma en el nombre`() {
        BancoPanel().panel.enviarComando("U,N", 1)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `no se puede enviar un valor negativo`() {
        BancoPanel().panel.enviarComando(Comandos.UON, -1)
    }

    @Test
    fun `el comando se envia aunque el valor sea absurdo para que el Nodo lo rechace`() {
        val b = BancoPanel()
        b.panel.enviarComando(Comandos.UON, 99_999)
        assertEquals(listOf(Protocolo.codificar(Trama.Cmd(100, Comandos.UON, 99_999))), b.comandos)
    }

    // ------------------------------------------------ modo de pruebas

    @Test
    fun `enviarCrudo manda el texto tal cual`() {
        val b = BancoPanel()
        b.panel.enviarCrudo("\$HB,5*00")
        assertEquals(listOf("\$HB,5*00"), b.enviadas)
    }

    @Test
    fun `enviarDuplicado manda dos veces la misma trama y consume un seq`() {
        val b = BancoPanel(100)
        b.panel.enviarDuplicado(Comandos.UON, 80)
        val linea = Protocolo.codificar(Trama.Cmd(100, Comandos.UON, 80))
        assertEquals(listOf(linea, linea), b.enviadas)
        b.panel.tick()
        assertEquals(Protocolo.codificar(Trama.Hb(101)), b.enviadas[2])
    }

    // ------------------------------------------------ DATA y enlace

    @Test
    fun `el DATA actualiza el estado y avisa una sola vez que el enlace se establecio`() {
        val b = BancoPanel()
        b.recibir(data(1, nivel = 62))
        b.t += 500
        b.recibir(data(2, nivel = 63))
        val e = b.panel.estado()
        assertEquals(data(2, nivel = 63), e.data)
        assertEquals(0L, e.msDesdeData)
        assertTrue(e.enlaceOk)
        assertEquals(2, e.dataRecibidas)
        assertEquals(1, b.eventos.count { it == EventoPanel.EnlaceEstablecido })
    }

    @Test
    fun `sin DATA por mas de 20 s el enlace se declara perdido y se recupera con otro DATA`() {
        val b = BancoPanel()
        b.recibir(data(1))
        b.avanzar(20_000)
        assertTrue(b.panel.estado().enlaceOk)             // exactamente 20 s: todavia no
        b.avanzar(1)
        assertFalse(b.panel.estado().enlaceOk)
        assertTrue(EventoPanel.EnlacePerdido in b.eventos)

        b.recibir(data(2))
        assertTrue(b.panel.estado().enlaceOk)
        assertEquals(2, b.eventos.count { it == EventoPanel.EnlaceEstablecido })
    }

    @Test
    fun `las perdidas se cuentan por saltos del seq`() {
        val b = BancoPanel()
        b.recibir(data(10))
        b.recibir(data(11))
        b.recibir(data(14))                               // faltaron 12 y 13
        val e = b.panel.estado()
        assertEquals(3, e.dataRecibidas)
        assertEquals(2, e.dataPerdidas)
        assertEquals(40, e.perdidaPorcentaje.toInt())     // 2 de 5
    }

    @Test
    fun `la vuelta del seq de 65535 a 0 no cuenta como perdida`() {
        val b = BancoPanel()
        b.recibir(data(65_534))
        b.recibir(data(65_535))
        b.recibir(data(0))
        assertEquals(0, b.panel.estado().dataPerdidas)
        b.recibir(data(3))                                // faltaron 1 y 2
        assertEquals(2, b.panel.estado().dataPerdidas)
    }

    @Test
    fun `una repeticion o un reinicio del Nodo no cuentan como perdida`() {
        val b = BancoPanel()
        b.recibir(data(500))
        b.recibir(data(500))                              // repetido
        b.recibir(data(0))                                // el Nodo reinicio su contador
        b.recibir(data(1))
        assertEquals(0, b.panel.estado().dataPerdidas)
    }

    @Test
    fun `NivelCritico avisa una vez por cada cruce bajo 10`() {
        val b = BancoPanel()
        b.recibir(data(1, nivel = 50))
        b.recibir(data(2, nivel = 9))
        b.recibir(data(3, nivel = 8))                     // sigue critico: no repite
        b.recibir(data(4, nivel = 12))
        b.recibir(data(5, nivel = 9))                     // nuevo cruce
        assertEquals(
            listOf(EventoPanel.NivelCritico(9), EventoPanel.NivelCritico(9)),
            b.eventos.filterIsInstance<EventoPanel.NivelCritico>(),
        )
    }

    @Test
    fun `un primer DATA con nivel critico tambien avisa`() {
        val b = BancoPanel()
        b.recibir(data(1, nivel = 5))
        assertTrue(EventoPanel.NivelCritico(5) in b.eventos)
    }

    @Test
    fun `BombaCambio solo se emite desde el segundo DATA`() {
        val b = BancoPanel()
        b.recibir(data(1, bomba = true))
        assertTrue(b.eventos.none { it is EventoPanel.BombaCambio })
        b.recibir(data(2, bomba = false))
        assertTrue(EventoPanel.BombaCambio(false) in b.eventos)
    }

    @Test
    fun `los cambios de fail-safe del Nodo se informan`() {
        val b = BancoPanel()
        b.recibir(data(1, fs = false))
        b.recibir(data(2, fs = true))
        b.recibir(data(3, fs = false))
        assertEquals(
            listOf(EventoPanel.FailSafeNodoActivado, EventoPanel.FailSafeNodoDesactivado),
            b.eventos.filter { it is EventoPanel.FailSafeNodoActivado || it is EventoPanel.FailSafeNodoDesactivado },
        )
    }

    @Test
    fun `un primer DATA ya en fail-safe lo informa`() {
        val b = BancoPanel()
        b.recibir(data(1, fs = true))
        assertTrue(EventoPanel.FailSafeNodoActivado in b.eventos)
    }

    @Test
    fun `las lineas ilegibles se cuentan y los latidos o comandos recibidos se ignoran`() {
        val b = BancoPanel()
        b.panel.procesarLinea("basura")
        b.panel.procesarLinea("\$HB,5*14")                // checksum malo
        b.recibir(Trama.Hb(5))                            // valida pero no es para el Panel
        b.recibir(Trama.Cmd(6, Comandos.UON, 80))
        assertEquals(2, b.panel.estado().tramasInvalidas)
        assertNull(b.panel.estado().data)
    }

    // ------------------------------------------------ latencia y modo manual

    @Test
    fun `la latencia ultima y promedio se calculan con los ACK recibidos`() {
        val b = BancoPanel()
        b.panel.enviarComando(Comandos.UON, 80)
        b.t += 30
        b.recibir(Trama.Ack(100))
        b.panel.enviarComando(Comandos.UOFF, 60)
        b.t += 50
        b.recibir(Trama.Ack(101))
        val e = b.panel.estado()
        assertEquals(50L, e.ultimaLatenciaMs)
        assertEquals(40L, e.latenciaPromedioMs)
    }

    @Test
    fun `sin ACK todavia no hay latencia`() {
        val e = BancoPanel().panel.estado()
        assertNull(e.ultimaLatenciaMs)
        assertNull(e.latenciaPromedioMs)
    }

    @Test
    fun `la cuenta regresiva del manual arranca con el ACK de BOMBA y se borra con AUTO`() {
        val b = BancoPanel()
        b.panel.enviarComando(Comandos.BOMBA, 1)
        b.t += 40
        b.recibir(Trama.Ack(100))                         // el Nodo empezo a contar ~20 ms antes
        assertEquals(59_980L, b.panel.estado().manualRestanteMsEstimado)
        b.avanzar(10_000)
        assertEquals(49_980L, b.panel.estado().manualRestanteMsEstimado)

        b.panel.enviarComando(Comandos.AUTO, 1)           // seq 102: el latido de avanzar() uso el 101
        b.recibir(Trama.Ack(102))
        assertNull(b.panel.estado().manualRestanteMsEstimado)
    }

    @Test
    fun `si el DATA muestra manual sin que este Panel lo haya pedido la cuenta parte al verlo`() {
        val b = BancoPanel()
        b.recibir(data(1, manual = true))
        assertEquals(60_000L, b.panel.estado().manualRestanteMsEstimado)
        b.recibir(data(2, manual = false))
        assertNull(b.panel.estado().manualRestanteMsEstimado)
    }

    // ------------------------------------------------ transporte caido (Bluetooth desconectado)

    @Test
    fun `enlaceCaido declara el enlace perdido de inmediato y cancela los comandos`() {
        val b = BancoPanel()
        b.recibir(data(1))
        val res = mutableListOf<ResultadoComando>()
        b.panel.enviarComando(Comandos.UON, 80) { res += it }
        b.panel.enviarComando(Comandos.UOFF, 60) { res += it }

        b.panel.enlaceCaido()
        assertFalse(b.panel.estado().enlaceOk)
        assertTrue(EventoPanel.EnlacePerdido in b.eventos)
        assertEquals(listOf(ResultadoComando.SinRespuesta, ResultadoComando.Cancelado), res)
    }

    @Test
    fun `enlaceCaido sin haber tenido enlace no emite EnlacePerdido`() {
        val b = BancoPanel()
        b.panel.enlaceCaido()
        assertTrue(b.eventos.none { it == EventoPanel.EnlacePerdido })
    }

    @Test
    fun `enlaceCaido repetido no duplica el evento`() {
        val b = BancoPanel()
        b.recibir(data(1))
        b.panel.enlaceCaido()
        b.panel.enlaceCaido()
        assertEquals(1, b.eventos.count { it == EventoPanel.EnlacePerdido })
    }

    // ------------------------------------------------ corte con reconexión automática (corrección EVA2)

    @Test
    fun `enlaceInterrumpido avisa y cancela, pero el Panel sigue abierto`() {
        val b = BancoPanel()
        b.recibir(data(1))
        val res = mutableListOf<ResultadoComando>()
        b.panel.enviarComando(Comandos.UON, 80) { res += it }
        b.panel.enviarComando(Comandos.UOFF, 60) { res += it }

        b.panel.enlaceInterrumpido()
        assertFalse(b.panel.estado().enlaceOk)
        assertEquals(1, b.eventos.count { it == EventoPanel.EnlacePerdido })
        assertEquals(listOf(ResultadoComando.SinRespuesta, ResultadoComando.Cancelado), res)

        val enviadas = b.enviadas.size
        b.avanzar(2_000)
        assertTrue(b.enviadas.size > enviadas)        // sigue enviando latidos
    }

    @Test
    fun `tras enlaceInterrumpido el enlace se restablece solo con el siguiente DATA`() {
        val b = BancoPanel()
        b.recibir(data(1))
        b.panel.enlaceInterrumpido()
        b.recibir(data(2))
        assertTrue(b.panel.estado().enlaceOk)
        assertEquals(2, b.eventos.count { it == EventoPanel.EnlaceEstablecido })

        val res = mutableListOf<ResultadoComando>()
        b.panel.enviarComando(Comandos.AUTO, 1) { res += it }
        assertTrue(b.enviadas.last().contains("CMD"))
    }

    @Test
    fun `despues de enlaceCaido el Panel no envia nada mas`() {
        val b = BancoPanel()
        b.recibir(data(1))
        b.panel.enlaceCaido()
        val enviadas = b.enviadas.size
        b.avanzar(5_000)
        assertEquals(enviadas, b.enviadas.size)
    }
}
