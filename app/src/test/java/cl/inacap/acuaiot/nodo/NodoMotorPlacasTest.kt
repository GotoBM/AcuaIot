package cl.inacap.acuaiot.nodo

import cl.inacap.acuaiot.protocolo.CodigoError
import cl.inacap.acuaiot.protocolo.Comandos
import cl.inacap.acuaiot.protocolo.Perfil
import cl.inacap.acuaiot.protocolo.Protocolo
import cl.inacap.acuaiot.protocolo.Trama
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private fun lineaConCs(cuerpo: String) =
    "\$$cuerpo*" + Protocolo.checksum(cuerpo).toString(16).uppercase().padStart(2, '0')

/** Nodo con el perfil Placas: filtro de nivel cada 200 ms y análisis de tramas como el .ino. */
private class BancoPlaca(nivel: Int) {
    var t = 5_000L
    val motor = NodoMotor({ t }, nivel, Perfil.PLACAS.decodificador, filtrarNivel = true)
    val eventos = mutableListOf<EventoNodo>()

    init {
        motor.alEvento = { eventos += it }
    }

    fun avanzar(ms: Long): Trama.Data? {
        t += ms
        return motor.tick()
    }

    /** Una lectura del sensor (cada 200 ms). */
    fun lectura() = avanzar(200)

    fun nivel() = motor.estado().nivel
    fun cmd(seq: Int, nombre: String, valor: Int) =
        motor.procesarLinea(Protocolo.codificar(Trama.Cmd(seq, nombre, valor)))
}

class NodoMotorPlacasTest {

    // Secuencias calculadas aparte con aritmética de 32 bits (como el Arduino), no con este código.
    private val subida = listOf(30, 51, 66, 76, 83, 88, 92, 94, 96, 97, 98, 99)
    private val bajada = listOf(70, 49, 34, 24, 17, 12, 8, 6, 4, 3, 2, 1, 1, 1, 0, 0)

    @Test
    fun `la primera lectura toma el valor del sensor sin suavizar`() {
        val b = BancoPlaca(0)
        b.motor.fijarNivel(80)
        b.lectura()
        assertEquals(80, b.nivel())                      // no 24 (= 0,3 x 80)
    }

    @Test
    fun `el nivel sigue al sensor con el filtro 0,7 y 0,3 al subir`() {
        val b = BancoPlaca(0)
        b.lectura()
        b.motor.fijarNivel(100)
        for (esperado in subida) {
            b.lectura()
            assertEquals(esperado, b.nivel())
        }
    }

    @Test
    fun `el nivel sigue al sensor con el filtro 0,7 y 0,3 al bajar`() {
        val b = BancoPlaca(100)
        b.lectura()
        b.motor.fijarNivel(0)
        for (esperado in bajada) {
            b.lectura()
            assertEquals(esperado, b.nivel())
        }
    }

    @Test
    fun `fijarNivel no cambia el nivel hasta la siguiente lectura`() {
        val b = BancoPlaca(0)
        b.lectura()
        b.motor.fijarNivel(100)
        assertEquals(0, b.nivel())
        b.avanzar(199)
        assertEquals(0, b.nivel())
        b.avanzar(1)
        assertEquals(30, b.nivel())
    }

    @Test
    fun `varias llamadas dentro de los 200 ms hacen una sola lectura`() {
        val b = BancoPlaca(0)
        b.lectura()
        b.motor.fijarNivel(100)
        repeat(4) { b.avanzar(50) }
        assertEquals(30, b.nivel())
    }

    @Test
    fun `la bomba enciende cuando el nivel filtrado llega a 70`() {
        val b = BancoPlaca(0)
        b.lectura()
        b.motor.fijarNivel(100)
        repeat(3) {                                       // 30, 51, 66
            b.lectura()
            assertFalse(b.motor.estado().bomba)
        }
        b.lectura()                                       // 76
        assertTrue(b.motor.estado().bomba)
    }

    @Test
    fun `la marcha en seco se evalua con el nivel filtrado`() {
        val b = BancoPlaca(100)
        b.lectura()
        b.motor.fijarNivel(0)
        repeat(6) { b.lectura() }                         // el nivel llega a 12
        assertEquals(12, b.nivel())
        assertEquals(Trama.Ack(1), b.cmd(1, Comandos.BOMBA, 1))

        b.lectura()                                       // 8: bajo el minimo
        assertFalse(b.motor.estado().bomba)
        assertTrue(b.motor.estado().manual)
        assertEquals(Trama.Ack(2, CodigoError.E05), b.cmd(2, Comandos.BOMBA, 1))
    }

    @Test
    fun `el DATA informa el nivel filtrado`() {
        val b = BancoPlaca(0)
        b.lectura()                                       // +200: nivel 0
        b.motor.fijarNivel(100)
        b.lectura(); b.lectura(); b.lectura()             // +400, +600, +800: 30, 51, 66
        val d = b.lectura()                               // +1000: 76 y toca reportar
        assertEquals(76, d!!.nivel)
    }

    // ------------------------------------------------ análisis de tramas de la placa

    @Test
    fun `un latido con campos vacios es valido para la placa y no para la app estricta`() {
        val b = BancoPlaca(50)
        assertNull(b.motor.procesarLinea(lineaConCs("HB,,5")))
        assertTrue(b.eventos.none { it is EventoNodo.TramaRechazada })

        val estricto = NodoMotor({ 5_000L }, 50)
        assertEquals(Trama.Ack(0, CodigoError.E01), estricto.procesarLinea(lineaConCs("HB,,5")))
    }

    @Test
    fun `un comando con campos vacios se ejecuta como en la placa`() {
        val b = BancoPlaca(50)
        assertEquals(Trama.Ack(7), b.motor.procesarLinea(lineaConCs("CMD,,7,,UON,,80,")))
        assertEquals(80, b.motor.estado().uon)
    }

    @Test
    fun `un comando con nombre no imprimible es desconocido E02`() {
        val b = BancoPlaca(50)
        assertEquals(Trama.Ack(7, CodigoError.E02), b.motor.procesarLinea(lineaConCs("CMD,7,\u00e9X,1")))
    }

    // ------------------------------------------------ línea demasiado larga

    @Test
    fun `una linea demasiado larga recibe ACK 0 E01`() {
        val b = BancoPlaca(50)
        assertEquals(Trama.Ack(0, CodigoError.E01), b.motor.lineaDemasiadoLarga())
        val rechazo = b.eventos.filterIsInstance<EventoNodo.TramaRechazada>().single()
        assertEquals(CodigoError.E01, rechazo.error)
        assertEquals(0, rechazo.seq)
    }

    @Test
    fun `una linea demasiado larga no consume el numero de secuencia`() {
        val b = BancoPlaca(50)
        b.motor.lineaDemasiadoLarga()
        // El seq 0 sigue libre: un latido con seq 0 se acepta (no da E04).
        assertNull(b.motor.procesarLinea(Protocolo.codificar(Trama.Hb(0))))
    }

    @Test
    fun `una linea demasiado larga no renueva el vigilante de enlace`() {
        val b = BancoPlaca(50)
        b.avanzar(10_000)
        b.motor.lineaDemasiadoLarga()
        b.avanzar(5_001)                                  // 15,001 s desde el arranque, sin tramas validas
        assertTrue(b.motor.estado().failsafe)
    }
}
