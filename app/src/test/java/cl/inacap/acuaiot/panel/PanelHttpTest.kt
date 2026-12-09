package cl.inacap.acuaiot.panel

import cl.inacap.acuaiot.enlace.RespuestaHttp
import cl.inacap.acuaiot.enlace.TransporteHttp
import cl.inacap.acuaiot.protocolo.CodigoError
import cl.inacap.acuaiot.protocolo.Comandos
import cl.inacap.acuaiot.protocolo.Protocolo
import cl.inacap.acuaiot.protocolo.Reglas
import cl.inacap.acuaiot.protocolo.Resultado
import cl.inacap.acuaiot.protocolo.Trama
import cl.inacap.acuaiot.seguridad.Firma
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

private const val CLAVE = "acuaiot-demo-2026"

/**
 * La placa en Kotlin, con las mismas reglas que firmware.ino: firma, contador creciente,
 * checksum y rangos. Permite probar PanelHttp sin red ni ESP32.
 */
private class PlacaFalsa(clave: String = CLAVE) : TransporteHttp {
    private val k = clave.toByteArray()
    var enLinea = true
    var nivel = 50
    var bomba = false
    var manual = false
    var uon = Reglas.UON_DEF
    var uoff = Reglas.UOFF_DEF
    var ultimoN = 0L
    var seqTx = 0
    var latidos = 0
    var reenviarGrabada = false
    private var grabada: RespuestaHttp? = null
    val aceptados = mutableListOf<String>()
    val rechazos = mutableListOf<Int>()

    override fun get(ruta: String, parametros: List<Pair<String, String>>): RespuestaHttp {
        if (!enLinea) throw IOException("sin ruta al host")
        val p = parametros.toMap()
        return when (ruta) {
            "lectura" -> {
                val r = p["r"] ?: return RespuestaHttp(400, "falta el desafio r\n")
                // Un atacante en la red grabó una lectura y la reenvía en vez de la real.
                if (reenviarGrabada) grabada?.let { return it }
                val t = Protocolo.codificar(Trama.Data(seqTx++, nivel, bomba, manual, uon, uoff, false))
                RespuestaHttp(200, "$t;${Firma.hmacHex(k, Firma.mensajeLectura(r, t))}\n").also { grabada = it }
            }
            "cmd" -> cmd(p["n"] ?: "", p["trama"] ?: "", p["sig"] ?: "")
            else -> RespuestaHttp(404, "no existe\n")
        }
    }

    private fun ack(http: Int, seq: Int, e: CodigoError? = null): RespuestaHttp {
        if (http != 200) rechazos += http
        return RespuestaHttp(http, Protocolo.codificar(Trama.Ack(seq, e)) + "\n")
    }

    private fun cmd(sN: String, trama: String, sig: String): RespuestaHttp {
        if (!Firma.verificar(k, Firma.mensajeComando(sN.toLongOrNull() ?: -1, trama), sig)) {
            return ack(401, 0, CodigoError.E06)
        }
        val n = sN.toLongOrNull() ?: return ack(409, 0, CodigoError.E04)
        if (n <= ultimoN) return ack(409, 0, CodigoError.E04)
        ultimoN = n
        val t = (Protocolo.decodificar(trama) as? Resultado.Valida)?.trama ?: return ack(400, 0, CodigoError.E01)
        return when (t) {
            is Trama.Hb -> { latidos++; ack(200, t.seq) }
            is Trama.Cmd -> {
                val error = when (t.nombre) {
                    Comandos.UON -> if (Reglas.uonValido(t.valor, uoff)) { uon = t.valor; null } else CodigoError.E03
                    Comandos.BOMBA -> when {
                        t.valor !in 0..1 -> CodigoError.E03
                        t.valor == 1 && nivel < Reglas.NIVEL_MIN_SECO -> CodigoError.E05
                        else -> { manual = true; bomba = t.valor == 1; null }
                    }
                    Comandos.AUTO -> { manual = false; null }
                    else -> CodigoError.E02
                }
                if (error == null) { aceptados += "${t.nombre}=${t.valor}"; ack(200, t.seq) }
                else ack(if (error == CodigoError.E01) 400 else 422, t.seq, error)
            }
            else -> ack(400, t.seq, CodigoError.E01)
        }
    }
}

private class Banco(clavePanel: String = CLAVE, clavePlaca: String = CLAVE, contadorFijo: Boolean = false) {
    var t = 0L
    val placa = PlacaFalsa(clavePlaca)
    val eventos = mutableListOf<EventoPanel>()
    val trafico = mutableListOf<String>()
    val panel = PanelHttp(
        { t }, placa, clavePanel.toByteArray(),
        contadorBase = if (contadorFijo) ({ 1_000L }) else ({ 1_000L + t }),
        seqInicial = 1,
    ).also {
        it.alEvento = { e -> eventos += e }
        it.alTrafico = { s -> trafico += s }
    }

    /** Avanza el reloj en pasos de 200 ms (como Sesion) llamando a tick. */
    fun avanzar(ms: Long) {
        val fin = t + ms
        while (t < fin) { panel.tick(); t += 200 }
        panel.tick()
    }

    fun resultados() = eventos.filterIsInstance<EventoPanel.ComandoTerminado>().map { it.resultado }
}

class PanelHttpTest {

    @Test
    fun `una lectura firmada establece el enlace y entrega el dato`() {
        val b = Banco()
        b.placa.nivel = 63
        b.panel.tick()
        val e = b.panel.estado()
        assertTrue(e.enlaceOk)
        assertEquals(63, e.data?.nivel)
        assertEquals(listOf<EventoPanel>(EventoPanel.EnlaceEstablecido), b.eventos)
        assertEquals("Conectado", b.panel.textoEstado)
    }

    @Test
    fun `consulta la placa una vez por segundo`() {
        val b = Banco()
        b.avanzar(5_000)
        assertEquals(6, b.panel.estado().dataRecibidas)
    }

    @Test
    fun `con otra clave las lecturas se descartan y no hay enlace`() {
        val b = Banco(clavePanel = "clave-del-panel", clavePlaca = "clave-de-la-placa")
        b.avanzar(3_000)
        val e = b.panel.estado()
        assertFalse(e.enlaceOk)
        assertEquals(null, e.data)
        assertTrue(e.tramasInvalidas >= 3)
        assertTrue(b.trafico.any { "firma inválida" in it })
    }

    @Test
    fun `una lectura vieja reenviada por un tercero se rechaza`() {
        val b = Banco()
        b.placa.nivel = 70
        b.panel.tick()                       // lectura real de 70 % (el atacante la graba)
        b.placa.reenviarGrabada = true       // desde ahora responde siempre esa lectura vieja
        b.placa.nivel = 5                    // mientras, el estanque se vacía
        b.avanzar(3_000)
        assertEquals(1, b.panel.estado().dataRecibidas)
        assertTrue(b.panel.estado().tramasInvalidas >= 3)
        assertTrue(b.trafico.any { "lectura reenviada" in it })
    }

    @Test
    fun `cada consulta de lectura lleva un desafio nuevo de 32 hex`() {
        val desafios = mutableListOf<String>()
        val panel = PanelHttp(
            { 0L },
            { _, params -> desafios += params.toMap().getValue("r"); throw IOException("sin red") },
            CLAVE.toByteArray(), seqInicial = 1,
        )
        panel.tick()
        assertEquals(32, desafios.single().length)
        assertTrue(desafios.single().all { it in "0123456789abcdef" })
        assertTrue(Firma.nuevoDesafio() != Firma.nuevoDesafio())
    }

    @Test
    fun `un comando firmado se acepta y la placa lo aplica`() {
        val b = Banco()
        b.panel.tick()
        b.panel.enviarComando(Comandos.UON, 55)
        b.avanzar(200)
        assertEquals(55, b.placa.uon)
        assertTrue(b.resultados().single() is ResultadoComando.Aceptado)
        assertTrue(b.trafico.any { it == "cmd UON=55 -> 200 ACK OK" })
    }

    @Test
    fun `un rechazo de la placa llega con su codigo`() {
        val b = Banco()
        b.placa.nivel = 5
        b.panel.tick()
        b.panel.enviarComando(Comandos.BOMBA, 1)
        b.avanzar(200)
        assertEquals(CodigoError.E05, (b.resultados().single() as ResultadoComando.Rechazado).error)
        assertFalse(b.placa.bomba)
    }

    @Test
    fun `firma alterada da 401 y la placa no aplica nada`() {
        val b = Banco()
        b.panel.tick()
        b.panel.enviarFirmaAlterada(Comandos.BOMBA, 1)
        assertFalse(b.placa.bomba)
        assertEquals(listOf(401), b.placa.rechazos)
        assertTrue(b.trafico.any { it == "cmd firma alterada -> 401 ACK ERR E06" })
        assertTrue(b.eventos.any { it is EventoPanel.AckNoSolicitado && it.ack.error == CodigoError.E06 })
    }

    @Test
    fun `el mismo comando repetido da 409 la segunda vez`() {
        val b = Banco()
        b.panel.tick()
        b.panel.enviarDuplicado(Comandos.UON, 60)
        assertEquals(listOf("UON=60"), b.placa.aceptados)
        assertEquals(listOf(409), b.placa.rechazos)
        assertTrue(b.trafico.any { it == "cmd repetido -> 409 ACK ERR E04" })
    }

    @Test
    fun `el contador crece aunque la hora no avance`() {
        val b = Banco(contadorFijo = true)
        b.panel.tick()
        repeat(3) { b.panel.enviarComando(Comandos.AUTO, 1) }
        b.avanzar(1_000)
        assertEquals(3, b.placa.aceptados.size)
        assertTrue(b.placa.rechazos.isEmpty())
    }

    @Test
    fun `envia un latido firmado cada 5 segundos si no hay comandos`() {
        val b = Banco()
        b.avanzar(11_000)
        assertEquals(3, b.placa.latidos)   // al conectar, a los 5 s y a los 10 s
    }

    @Test
    fun `sin red avisa y reintenta con espera creciente hasta 30 s`() {
        val b = Banco()
        b.panel.tick()
        b.placa.enLinea = false
        b.avanzar(1_000)
        assertTrue(EventoPanel.EnlacePerdido in b.eventos)
        assertTrue(b.panel.textoEstado.startsWith("Reconectando"))
        b.trafico.clear()
        b.avanzar(120_000)
        val esperas = b.trafico.filter { "reintento en" in it }.map { it.substringAfter("reintento en ").substringBefore(" ms").toLong() }
        assertEquals(listOf(2_000L, 4_000L, 8_000L, 16_000L, 30_000L, 30_000L), esperas.take(6))
    }

    @Test
    fun `al volver la red se recupera solo y envia los comandos en cola`() {
        val b = Banco()
        b.panel.tick()
        b.placa.enLinea = false
        b.avanzar(1_000)
        b.panel.enviarComando(Comandos.UON, 58)
        b.avanzar(3_000)
        assertEquals(Reglas.UON_DEF, b.placa.uon)
        assertEquals(1, b.panel.estado().comandosEnCola)

        b.placa.enLinea = true
        b.avanzar(10_000)
        assertTrue(b.panel.estado().enlaceOk)
        assertEquals(58, b.placa.uon)
        assertEquals(2, b.eventos.count { it == EventoPanel.EnlaceEstablecido })
        assertTrue(b.resultados().single() is ResultadoComando.Aceptado)
    }

    @Test
    fun `un comando que espera mas de 60 s sin enlace caduca y no se aplica`() {
        val b = Banco()
        b.panel.tick()
        b.placa.enLinea = false
        b.avanzar(1_000)
        b.panel.enviarComando(Comandos.BOMBA, 1)
        b.avanzar(61_000)
        b.placa.enLinea = true
        b.avanzar(35_000)
        assertFalse(b.placa.bomba)
        assertEquals(listOf<ResultadoComando>(ResultadoComando.Caducado), b.resultados())
    }

    @Test
    fun `cerrar cancela los comandos pendientes`() {
        val b = Banco()
        b.placa.enLinea = false
        b.panel.enviarComando(Comandos.AUTO, 1)
        b.panel.cerrar()
        assertEquals(listOf<ResultadoComando>(ResultadoComando.Cancelado), b.resultados())
    }
}
