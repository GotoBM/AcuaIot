package cl.inacap.acuaiot.panel

import cl.inacap.acuaiot.protocolo.Comandos
import cl.inacap.acuaiot.protocolo.Perfil
import cl.inacap.acuaiot.protocolo.Protocolo
import cl.inacap.acuaiot.protocolo.Trama
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private fun lineaConCs(cuerpo: String) =
    "\$$cuerpo*" + Protocolo.checksum(cuerpo).toString(16).uppercase().padStart(2, '0')

/** Panel con el perfil Placas: se comporta como el Nodo 2. */
private class BancoPanelPlaca(seqInicial: Int = 0) {
    var t = 10_000L
    val enviadas = mutableListOf<String>()
    val eventos = mutableListOf<EventoPanel>()
    val panel = PanelCliente({ t }, { enviadas += it }, seqInicial, Perfil.PLACAS.decodificador, comoPlacas = true)

    init {
        panel.alEvento = { eventos += it }
    }

    fun avanzar(ms: Long) {
        t += ms
        panel.tick()
    }
}

class PanelClientePlacasTest {

    @Test
    fun `el primer latido sale al segundo con seq 0 y luego uno por segundo`() {
        val b = BancoPanelPlaca()
        b.panel.tick()
        assertTrue(b.enviadas.isEmpty())                   // al arrancar todavia no
        b.avanzar(999)
        assertTrue(b.enviadas.isEmpty())
        b.avanzar(1)
        assertEquals(listOf(Protocolo.codificar(Trama.Hb(0))), b.enviadas)
        b.avanzar(1_000)
        assertEquals(Protocolo.codificar(Trama.Hb(1)), b.enviadas[1])
    }

    @Test
    fun `el seq da la vuelta de 65535 a 0 como un entero de 16 bits`() {
        val b = BancoPanelPlaca(seqInicial = 65_535)
        b.avanzar(1_000)
        b.avanzar(1_000)
        assertEquals(Protocolo.codificar(Trama.Hb(65_535)), b.enviadas[0])
        assertEquals(Protocolo.codificar(Trama.Hb(0)), b.enviadas[1])
    }

    @Test
    fun `un comando enviado antes del primer latido usa el seq 0`() {
        val b = BancoPanelPlaca()
        b.panel.enviarComando(Comandos.UON, 80)
        assertEquals(listOf(Protocolo.codificar(Trama.Cmd(0, Comandos.UON, 80))), b.enviadas)
    }

    @Test
    fun `el seq inicial 0 solo es valido en el perfil Placas`() {
        PanelCliente({ 0L }, { }, 0, comoPlacas = true)    // no debe lanzar
        var lanzo = false
        try {
            PanelCliente({ 0L }, { }, 0)
        } catch (e: IllegalArgumentException) {
            lanzo = true
        }
        assertTrue(lanzo)
    }

    @Test
    fun `acepta como confirmacion lo que el Nodo 2 acepta`() {
        val b = BancoPanelPlaca(seqInicial = 7)
        val res = mutableListOf<ResultadoComando>()
        b.panel.enviarComando(Comandos.UON, 80) { res += it }
        b.panel.procesarLinea(lineaConCs("ACK,7,OK,E01"))   // sobra un campo: la placa lo acepta
        assertEquals(listOf<ResultadoComando>(ResultadoComando.Aceptado(0)), res)
    }

    @Test
    fun `acepta un DATA con campos de mas`() {
        val b = BancoPanelPlaca()
        b.panel.procesarLinea(lineaConCs("DATA,1,55,1,0,70,40,0,9"))
        assertEquals(55, b.panel.estado().data!!.nivel)
    }

    @Test
    fun `tolera campos vacios en un DATA`() {
        val b = BancoPanelPlaca()
        b.panel.procesarLinea(lineaConCs("DATA,,1,55,1,0,70,40,0"))
        assertEquals(55, b.panel.estado().data!!.nivel)
    }
}
