package cl.inacap.acuaiot.enlace

import cl.inacap.acuaiot.nodo.EventoNodo
import cl.inacap.acuaiot.panel.ResultadoComando
import cl.inacap.acuaiot.protocolo.Comandos
import cl.inacap.acuaiot.protocolo.Perfil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private class BancoEnlacePlacas(nivel: Int = 50) {
    var t = 20_000L
    val enlace = EnlaceMemoria({ t }, nivel, 100, 0, Perfil.PLACAS)
    val eventosNodo = mutableListOf<EventoNodo>()

    init {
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
}

class EnlaceMemoriaPlacasTest {

    @Test
    fun `el Panel ve el nivel suavizado por el filtro del Nodo`() {
        val b = BancoEnlacePlacas(nivel = 80)
        b.correr(2_000)
        val inicial = b.enlace.panel.estado().data!!
        assertEquals(80, inicial.nivel)                    // la primera lectura toma el sensor tal cual
        assertTrue(inicial.bomba)

        b.enlace.nodo.fijarNivel(0)
        b.correr(1_000)                                    // un DATA mas: el filtro apenas empezo a bajar
        val intermedio = b.enlace.panel.estado().data!!.nivel
        assertTrue(intermedio in 1..79)

        b.correr(8_000)                                    // el filtro converge
        val final = b.enlace.panel.estado().data!!
        assertEquals(0, final.nivel)
        assertFalse(final.bomba)
    }

    @Test
    fun `la numeracion del Panel parte de cero como el Nodo 2`() {
        val b = BancoEnlacePlacas()
        b.correr(1_500)                                    // el primer latido (seq 0) salio al segundo
        val res = mutableListOf<ResultadoComando>()
        b.enlace.panel.enviarComando(Comandos.UON, 80) { res += it }
        assertTrue(res.single() is ResultadoComando.Aceptado)
        assertTrue(EventoNodo.ComandoAceptado(1, Comandos.UON, 80) in b.eventosNodo)   // seq 1
    }

    @Test
    fun `el corte del enlace lleva al fail-safe igual que en el perfil Seguro`() {
        val b = BancoEnlacePlacas()
        b.correr(2_000)
        b.enlace.cortarEnlace()
        b.correr(16_000)
        assertTrue(b.enlace.nodo.estado().failsafe)
        assertTrue(EventoNodo.FailSafeActivado in b.eventosNodo)
    }
}
