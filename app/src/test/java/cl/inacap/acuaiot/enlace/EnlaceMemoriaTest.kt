package cl.inacap.acuaiot.enlace

import cl.inacap.acuaiot.nodo.EventoNodo
import cl.inacap.acuaiot.panel.EventoPanel
import cl.inacap.acuaiot.panel.ResultadoComando
import cl.inacap.acuaiot.protocolo.CodigoError
import cl.inacap.acuaiot.protocolo.Comandos
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Nodo y Panel conectados en memoria, con reloj falso. */
private class BancoEnlace(nivel: Int = 50, retardo: Long = 0, seqInicial: Int = 100) {
    var t = 20_000L
    val enlace = EnlaceMemoria({ t }, nivel, seqInicial, retardo)
    val eventosPanel = mutableListOf<EventoPanel>()
    val eventosNodo = mutableListOf<EventoNodo>()

    init {
        enlace.panel.alEvento = { eventosPanel += it }
        enlace.nodo.alEvento = { eventosNodo += it }
    }

    fun correr(ms: Long, paso: Long = 100) {
        var corrido = 0L
        while (corrido < ms) {
            t += paso
            corrido += paso
            enlace.tick()
        }
    }

    fun comando(nombre: String, valor: Int, destino: MutableList<ResultadoComando>) =
        enlace.panel.enviarComando(nombre, valor) { destino += it }
}

class EnlaceMemoriaTest {

    @Test
    fun `con el enlace sano el Panel ve el estado del Nodo`() {
        val b = BancoEnlace(nivel = 80)
        b.correr(3_000)
        val e = b.enlace.panel.estado()
        assertTrue(e.enlaceOk)
        assertEquals(80, e.data!!.nivel)
        assertTrue(e.data!!.bomba)                        // 80 supera 70: AUTO la enciende
        assertEquals(70, e.data!!.uon)
        assertEquals(0, e.dataPerdidas)
    }

    @Test
    fun `un comando se aplica en el Nodo y el siguiente DATA lo refleja`() {
        val b = BancoEnlace()
        b.correr(1_500)
        val res = mutableListOf<ResultadoComando>()
        b.comando(Comandos.UON, 80, res)
        assertEquals(listOf<ResultadoComando>(ResultadoComando.Aceptado(0)), res)
        assertEquals(80, b.enlace.nodo.estado().uon)
        b.correr(1_000)
        assertEquals(80, b.enlace.panel.estado().data!!.uon)
    }

    @Test
    fun `la latencia medida es la ida y vuelta del enlace`() {
        val b = BancoEnlace(retardo = 20)
        b.correr(2_000, paso = 10)
        val res = mutableListOf<ResultadoComando>()
        b.comando(Comandos.UON, 80, res)
        b.correr(100, paso = 10)
        assertEquals(listOf<ResultadoComando>(ResultadoComando.Aceptado(40)), res)
        assertEquals(40L, b.enlace.panel.estado().ultimaLatenciaMs)
    }

    @Test
    fun `la marcha en seco se rechaza con E05 de punta a punta`() {
        val b = BancoEnlace(nivel = 5)
        b.correr(1_500)
        val res = mutableListOf<ResultadoComando>()
        b.comando(Comandos.BOMBA, 1, res)
        assertEquals(listOf<ResultadoComando>(ResultadoComando.Rechazado(CodigoError.E05, 0)), res)
        assertFalse(b.enlace.nodo.estado().bomba)
        assertTrue(EventoPanel.NivelCritico(5) in b.eventosPanel)
    }

    @Test
    fun `varios comandos seguidos se confirman en orden`() {
        val b = BancoEnlace(retardo = 20)
        b.correr(2_000, paso = 10)
        val res = mutableListOf<ResultadoComando>()
        b.comando(Comandos.UON, 80, res)
        b.comando(Comandos.UOFF, 75, res)
        b.comando(Comandos.BOMBA, 1, res)
        b.correr(500, paso = 10)
        assertEquals(3, res.size)
        assertTrue(res.all { it is ResultadoComando.Aceptado })
        val e = b.enlace.nodo.estado()
        assertEquals(80, e.uon)
        assertEquals(75, e.uoff)
        assertTrue(e.manual)
    }

    @Test
    fun `un comando duplicado da ACK OK y despues ACK E04`() {
        val b = BancoEnlace()
        b.correr(1_500)
        b.enlace.panel.enviarDuplicado(Comandos.UON, 80)
        val errores = b.eventosPanel
            .filterIsInstance<EventoPanel.AckNoSolicitado>()
            .map { it.ack.error }
        assertEquals(listOf(null, CodigoError.E04), errores)
        assertEquals(80, b.enlace.nodo.estado().uon)
    }

    @Test
    fun `una trama con checksum malo recibe ACK 0 E01 y no cambia nada`() {
        val b = BancoEnlace()
        b.correr(1_500)
        val antes = b.enlace.nodo.estado()
        b.enlace.panel.enviarCrudo("\$CMD,7,UON,80*00")
        assertEquals(antes, b.enlace.nodo.estado())
        assertTrue(
            b.eventosPanel.any { it is EventoPanel.AckNoSolicitado && it.ack.seq == 0 && it.ack.error == CodigoError.E01 },
        )
    }

    @Test
    fun `sin enlace los comandos vencen de a uno a los 2 s`() {
        val b = BancoEnlace()
        b.correr(1_500)
        b.enlace.cortarEnlace()
        val res = mutableListOf<ResultadoComando>()
        b.comando(Comandos.UON, 80, res)
        b.comando(Comandos.UOFF, 60, res)
        b.correr(2_100)
        assertEquals(listOf<ResultadoComando>(ResultadoComando.SinRespuesta), res)
        b.correr(2_100)
        assertEquals(listOf<ResultadoComando>(ResultadoComando.SinRespuesta, ResultadoComando.SinRespuesta), res)
        assertEquals(70, b.enlace.nodo.estado().uon)      // nada llego al Nodo
    }

    @Test
    fun `cortar el enlace lleva al Nodo a fail-safe y al Panel a enlace perdido`() {
        val b = BancoEnlace()
        b.correr(2_000)
        val res = mutableListOf<ResultadoComando>()
        b.comando(Comandos.UON, 80, res)
        b.comando(Comandos.UOFF, 75, res)
        b.comando(Comandos.BOMBA, 1, res)
        val antes = b.enlace.nodo.estado()
        assertTrue(antes.manual && antes.bomba && antes.uon == 80 && antes.uoff == 75)

        b.enlace.cortarEnlace()
        b.correr(10_000)
        assertFalse(b.enlace.nodo.estado().failsafe)      // 10 s: todavia no
        b.correr(6_000)
        val nodo = b.enlace.nodo.estado()
        assertTrue(nodo.failsafe)                         // 16 s: fail-safe
        assertFalse(nodo.manual)
        assertEquals(70, nodo.uon)
        assertEquals(40, nodo.uoff)
        assertTrue(b.enlace.panel.estado().enlaceOk)      // el Panel aun espera (< 20 s)

        b.correr(5_000)
        assertFalse(b.enlace.panel.estado().enlaceOk)     // 21 s sin DATA
        assertTrue(EventoPanel.EnlacePerdido in b.eventosPanel)
        assertTrue(EventoNodo.FailSafeActivado in b.eventosNodo)
    }

    @Test
    fun `al restablecer el enlace el Nodo sale de fail-safe y el Panel se reconecta`() {
        val b = BancoEnlace()
        b.correr(2_000)
        b.enlace.cortarEnlace()
        b.correr(21_000)
        assertTrue(b.enlace.nodo.estado().failsafe)
        assertFalse(b.enlace.panel.estado().enlaceOk)

        b.enlace.restablecerEnlace()
        b.correr(2_000)
        assertFalse(b.enlace.nodo.estado().failsafe)
        assertTrue(b.enlace.panel.estado().enlaceOk)
        assertEquals(2, b.eventosPanel.count { it == EventoPanel.EnlaceEstablecido })
        assertTrue(EventoNodo.FailSafeDesactivado in b.eventosNodo)
    }

    @Test
    fun `la cuenta regresiva del manual coincide en el Nodo y en el Panel y ambos vuelven a AUTO`() {
        val b = BancoEnlace()
        b.correr(1_500)
        val res = mutableListOf<ResultadoComando>()
        b.comando(Comandos.BOMBA, 1, res)
        b.correr(10_000)
        assertEquals(50_000L, b.enlace.nodo.estado().manualRestanteMs)
        assertEquals(50_000L, b.enlace.panel.estado().manualRestanteMsEstimado)

        b.correr(52_000)
        assertNull(b.enlace.nodo.estado().manualRestanteMs)
        assertNull(b.enlace.panel.estado().manualRestanteMsEstimado)
        assertTrue(EventoNodo.ManualCaducado in b.eventosNodo)
    }
}
