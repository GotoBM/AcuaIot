package cl.inacap.acuaiot.nodo

import cl.inacap.acuaiot.protocolo.CodigoError
import cl.inacap.acuaiot.protocolo.Comandos
import cl.inacap.acuaiot.protocolo.Protocolo
import cl.inacap.acuaiot.protocolo.Trama
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// "$cuerpo*CS" con checksum correcto, para mandar cuerpos mal formados.
private fun lineaConCs(cuerpo: String) =
    "\$$cuerpo*" + Protocolo.checksum(cuerpo).toString(16).uppercase().padStart(2, '0')

/** Nodo con reloj falso: el tiempo solo avanza cuando la prueba lo pide. */
private class Banco(nivel: Int = 50) {
    var t = 5_000L
    val motor = NodoMotor({ t }, nivel)
    val eventos = mutableListOf<EventoNodo>()
    private var seq = 100

    init {
        motor.alEvento = { eventos += it }
    }

    fun cmd(nombre: String, valor: Int, s: Int = seq++): Trama.Ack? =
        motor.procesarLinea(Protocolo.codificar(Trama.Cmd(s, nombre, valor)))

    fun hb(s: Int = seq++): Trama.Ack? = motor.procesarLinea(Protocolo.codificar(Trama.Hb(s)))

    fun cruda(cuerpo: String): Trama.Ack? = motor.procesarLinea(lineaConCs(cuerpo))

    fun avanzar(ms: Long): Trama.Data? {
        t += ms
        return motor.tick()
    }

    /** Pasa [segundos] enviando un latido por segundo, como el Panel. */
    fun conLatido(segundos: Int) {
        repeat(segundos) {
            t += 1_000
            hb()
            motor.tick()
        }
    }
}

class NodoMotorTest {

    // ------------------------------------------------ arranque y control automático

    @Test
    fun `arranca en AUTO con la bomba apagada y umbrales 70 y 40`() {
        val b = Banco()
        assertEquals(EstadoNodo(50, false, false, 70, 40, false, null), b.motor.estado())
    }

    @Test
    fun `histeresis enciende en 70 y apaga en 40`() {
        val b = Banco(50)
        fun conNivel(n: Int): Boolean {
            b.motor.fijarNivel(n)
            b.motor.tick()
            return b.motor.estado().bomba
        }
        assertFalse(conNivel(69))
        assertTrue(conNivel(70))     // el borde enciende
        assertTrue(conNivel(41))     // dentro de la banda se mantiene
        assertFalse(conNivel(40))    // el borde apaga
        assertFalse(conNivel(69))    // dentro de la banda se mantiene
    }

    @Test
    fun `bajo 10 por ciento la bomba se apaga aunque este en AUTO`() {
        val b = Banco(80)
        b.motor.tick()
        assertTrue(b.motor.estado().bomba)
        b.motor.fijarNivel(9)
        b.motor.tick()
        assertFalse(b.motor.estado().bomba)
    }

    @Test
    fun `fijarNivel limita el valor entre 0 y 100`() {
        val b = Banco()
        b.motor.fijarNivel(150)
        assertEquals(100, b.motor.estado().nivel)
        b.motor.fijarNivel(-5)
        assertEquals(0, b.motor.estado().nivel)
    }

    @Test
    fun `los eventos registran los cambios de bomba`() {
        val b = Banco(50)
        b.motor.fijarNivel(80); b.motor.tick()
        b.motor.fijarNivel(30); b.motor.tick()
        assertEquals(
            listOf(EventoNodo.BombaCambio(true), EventoNodo.BombaCambio(false)),
            b.eventos,
        )
    }

    // ------------------------------------------------ BOMBA, AUTO y marcha en seco

    @Test
    fun `BOMBA 1 es aceptada y fuerza el modo manual`() {
        val b = Banco(50)
        assertEquals(Trama.Ack(7), b.cmd(Comandos.BOMBA, 1, 7))
        val e = b.motor.estado()
        assertTrue(e.bomba)
        assertTrue(e.manual)
        assertTrue(EventoNodo.ComandoAceptado(7, Comandos.BOMBA, 1) in b.eventos)
        assertTrue(EventoNodo.BombaCambio(true) in b.eventos)
    }

    @Test
    fun `BOMBA 1 con nivel bajo 10 da E05 y no cambia nada`() {
        val b = Banco(5)
        assertEquals(Trama.Ack(7, CodigoError.E05), b.cmd(Comandos.BOMBA, 1, 7))
        val e = b.motor.estado()
        assertFalse(e.bomba)
        assertFalse(e.manual)
        val rechazo = b.eventos.filterIsInstance<EventoNodo.TramaRechazada>().single()
        assertEquals(CodigoError.E05, rechazo.error)
        assertEquals(7, rechazo.seq)
    }

    @Test
    fun `BOMBA con valor distinto de 0 o 1 es E03 aunque el nivel sea bajo`() {
        val b = Banco(5)
        assertEquals(Trama.Ack(7, CodigoError.E03), b.cmd(Comandos.BOMBA, 2, 7))
    }

    @Test
    fun `si el nivel cae bajo 10 en manual la bomba se apaga y el modo sigue manual`() {
        val b = Banco(50)
        b.cmd(Comandos.BOMBA, 1)
        b.motor.fijarNivel(5)
        b.motor.tick()
        val e = b.motor.estado()
        assertFalse(e.bomba)
        assertTrue(e.manual)
    }

    @Test
    fun `en manual la histeresis no actua y a los 60 s vuelve a AUTO`() {
        val b = Banco(90)
        b.motor.tick()
        assertTrue(b.motor.estado().bomba)           // AUTO: 90 supera 70

        b.cmd(Comandos.BOMBA, 0)                     // detener manualmente
        b.motor.tick()
        assertFalse(b.motor.estado().bomba)          // manual: no se reenciende sola

        b.conLatido(60)                              // justo 60 s: todavía manual
        assertTrue(b.motor.estado().manual)
        b.conLatido(1)                               // 61 s: caduca
        assertFalse(b.motor.estado().manual)
        assertTrue(EventoNodo.ManualCaducado in b.eventos)

        b.avanzar(200)
        assertTrue(b.motor.estado().bomba)           // AUTO retoma: 90 supera 70
    }

    @Test
    fun `manualRestanteMs descuenta el tiempo y es null en AUTO`() {
        val b = Banco(50)
        b.cmd(Comandos.BOMBA, 1)
        b.avanzar(10_000)
        assertEquals(50_000L, b.motor.estado().manualRestanteMs)
        b.cmd(Comandos.AUTO, 1)
        assertNull(b.motor.estado().manualRestanteMs)
    }

    @Test
    fun `AUTO 1 vuelve a automatico y AUTO 0 es E03`() {
        val b = Banco(50)
        b.cmd(Comandos.BOMBA, 1)
        assertEquals(Trama.Ack(8), b.cmd(Comandos.AUTO, 1, 8))
        assertFalse(b.motor.estado().manual)
        assertEquals(Trama.Ack(9, CodigoError.E03), b.cmd(Comandos.AUTO, 0, 9))
    }

    // ------------------------------------------------ umbrales

    @Test
    fun `UON respeta el rango 20 a 95 y la separacion de 5 sobre UOFF`() {
        val b = Banco()                                   // UOFF = 40
        assertEquals(CodigoError.E03, b.cmd(Comandos.UON, 19)?.error)
        assertEquals(CodigoError.E03, b.cmd(Comandos.UON, 96)?.error)
        assertEquals(CodigoError.E03, b.cmd(Comandos.UON, 44)?.error)   // 44 < 40 + 5
        assertEquals(70, b.motor.estado().uon)            // nada cambió
        assertTrue(b.cmd(Comandos.UON, 45)!!.ok)
        assertEquals(45, b.motor.estado().uon)
    }

    @Test
    fun `UOFF respeta el rango 5 a 90 y la separacion de 5 bajo UON`() {
        val b = Banco()                                   // UON = 70
        assertEquals(CodigoError.E03, b.cmd(Comandos.UOFF, 4)?.error)
        assertEquals(CodigoError.E03, b.cmd(Comandos.UOFF, 91)?.error)
        assertEquals(CodigoError.E03, b.cmd(Comandos.UOFF, 66)?.error)  // 66 > 70 - 5
        assertEquals(40, b.motor.estado().uoff)
        assertTrue(b.cmd(Comandos.UOFF, 65)!!.ok)
        assertEquals(65, b.motor.estado().uoff)
    }

    @Test
    fun `para subir la ventana hay que enviar primero UON y despues UOFF`() {
        val b = Banco()
        assertEquals(CodigoError.E03, b.cmd(Comandos.UOFF, 75)?.error)  // 70 - 5 = 65 < 75
        assertTrue(b.cmd(Comandos.UON, 80)!!.ok)
        assertTrue(b.cmd(Comandos.UOFF, 75)!!.ok)
        val e = b.motor.estado()
        assertEquals(80, e.uon)
        assertEquals(75, e.uoff)
    }

    @Test
    fun `un comando desconocido es E02 con su seq`() {
        val b = Banco()
        assertEquals(Trama.Ack(9, CodigoError.E02), b.cmd("XYZ", 1, 9))
    }

    // ------------------------------------------------ validación de tramas: E01 y E04

    @Test
    fun `trama ilegible responde E01 con seq 0 y no cambia el estado`() {
        val b = Banco()
        val antes = b.motor.estado()
        assertEquals(Trama.Ack(0, CodigoError.E01), b.motor.procesarLinea("\$HB,5*14"))   // checksum malo
        assertEquals(Trama.Ack(0, CodigoError.E01), b.motor.procesarLinea("hola"))
        assertEquals(Trama.Ack(0, CodigoError.E01), b.cruda("HB,abc"))
        assertEquals(antes, b.motor.estado())
    }

    @Test
    fun `trama mal formada con seq legible responde E01 con ese seq`() {
        val b = Banco()
        assertEquals(Trama.Ack(9, CodigoError.E01), b.cruda("FOO,9"))
        assertEquals(Trama.Ack(5, CodigoError.E01), b.cruda("CMD,5,UON"))
    }

    @Test
    fun `el Nodo rechaza con E01 las tramas DATA y ACK`() {
        val b = Banco()
        val data = Trama.Data(4, 50, bomba = false, manual = false, uon = 70, uoff = 40, failsafe = false)
        assertEquals(Trama.Ack(4, CodigoError.E01), b.motor.procesarLinea(Protocolo.codificar(data)))
        assertEquals(Trama.Ack(6, CodigoError.E01), b.motor.procesarLinea(Protocolo.codificar(Trama.Ack(6))))
    }

    @Test
    fun `el mismo seq dos veces seguidas es E04`() {
        val b = Banco()
        assertTrue(b.cmd(Comandos.UON, 80, 7)!!.ok)
        assertEquals(Trama.Ack(7, CodigoError.E04), b.cmd(Comandos.UON, 85, 7))
        assertEquals(80, b.motor.estado().uon)
    }

    @Test
    fun `un latido repetido tambien recibe E04 pero uno valido no recibe ACK`() {
        val b = Banco()
        assertNull(b.hb(8))
        assertEquals(Trama.Ack(8, CodigoError.E04), b.hb(8))
    }

    @Test
    fun `E04 tiene prioridad sobre E01 cuando el seq se alcanzo a leer`() {
        val b = Banco()
        b.cmd(Comandos.UON, 80, 7)
        assertEquals(Trama.Ack(7, CodigoError.E04), b.cruda("CMD,7,UON"))
    }

    @Test
    fun `un comando rechazado igual registra su seq`() {
        val b = Banco()
        assertEquals(CodigoError.E03, b.cmd(Comandos.UON, 5, 7)?.error)
        assertEquals(Trama.Ack(7, CodigoError.E04), b.cmd(Comandos.UON, 80, 7))
    }

    @Test
    fun `limite conocido la anti-repeticion solo compara con el ultimo seq`() {
        val b = Banco()
        assertTrue(b.cmd(Comandos.UON, 80, 7)!!.ok)
        assertTrue(b.cmd(Comandos.UON, 85, 8)!!.ok)
        assertTrue(b.cmd(Comandos.UON, 80, 7)!!.ok)       // un replay del 7 pasa
    }

    // ------------------------------------------------ fail-safe

    @Test
    fun `fail-safe se activa pasados 15 s sin tramas validas`() {
        val b = Banco()
        b.avanzar(15_000)
        assertFalse(b.motor.estado().failsafe)             // exactamente 15 s: todavia no
        b.avanzar(1)
        assertTrue(b.motor.estado().failsafe)
        assertTrue(EventoNodo.FailSafeActivado in b.eventos)
    }

    @Test
    fun `un latido valido reinicia el plazo`() {
        val b = Banco()
        b.avanzar(10_000)
        b.hb()
        b.avanzar(10_000)
        assertFalse(b.motor.estado().failsafe)
        b.avanzar(5_001)
        assertTrue(b.motor.estado().failsafe)
    }

    @Test
    fun `un comando rechazado no reinicia el plazo`() {
        val b = Banco()
        b.avanzar(10_000)
        assertEquals(CodigoError.E03, b.cmd(Comandos.UON, 5)?.error)
        b.avanzar(5_001)
        assertTrue(b.motor.estado().failsafe)
    }

    @Test
    fun `el fail-safe cancela el manual y restaura 70 y 40 pero no apaga la bomba`() {
        val b = Banco(50)
        b.cmd(Comandos.UON, 80)
        b.cmd(Comandos.UOFF, 75)
        b.cmd(Comandos.BOMBA, 1)
        val antes = b.motor.estado()
        assertTrue(antes.manual && antes.bomba && antes.uon == 80 && antes.uoff == 75)

        b.avanzar(15_001)
        val e = b.motor.estado()
        assertTrue(e.failsafe)
        assertFalse(e.manual)
        assertEquals(70, e.uon)
        assertEquals(40, e.uoff)
        assertTrue(e.bomba)             // nivel 50 esta dentro de la banda: AUTO la mantiene
    }

    @Test
    fun `el DATA informa el fail-safe y salir de el solo requiere un latido`() {
        val b = Banco()
        b.avanzar(15_001)
        val d = b.avanzar(1_000)!!
        assertTrue(d.failsafe)

        b.hb()
        assertFalse(b.motor.estado().failsafe)
        assertTrue(EventoNodo.FailSafeDesactivado in b.eventos)
        assertEquals(70, b.motor.estado().uon)             // los umbrales siguen en el valor por defecto
    }

    // ------------------------------------------------ reporte DATA

    @Test
    fun `el primer DATA sale al segundo y luego uno por segundo`() {
        val b = Banco()
        assertNull(b.avanzar(999))
        assertEquals(
            Trama.Data(0, 50, bomba = false, manual = false, uon = 70, uoff = 40, failsafe = false),
            b.avanzar(1),
        )
        assertNull(b.avanzar(999))
        assertEquals(1, b.avanzar(1)!!.seq)
    }

    @Test
    fun `el seq del DATA da la vuelta de 65535 a 0`() {
        val b = Banco()
        val secuencias = (0 until 65_537).map { b.avanzar(1_000)!!.seq }
        assertEquals(65_535, secuencias[65_535])
        assertEquals(0, secuencias[65_536])
    }

    @Test
    fun `el DATA refleja el estado tras un comando`() {
        val b = Banco(50)
        b.cmd(Comandos.BOMBA, 1)
        val d = b.avanzar(1_000)!!
        assertTrue(d.bomba)
        assertTrue(d.manual)
    }
}
