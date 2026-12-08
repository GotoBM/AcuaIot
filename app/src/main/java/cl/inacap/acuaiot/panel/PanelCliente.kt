package cl.inacap.acuaiot.panel

import cl.inacap.acuaiot.protocolo.Comandos
import cl.inacap.acuaiot.protocolo.Protocolo
import cl.inacap.acuaiot.protocolo.Reglas
import cl.inacap.acuaiot.protocolo.Resultado
import cl.inacap.acuaiot.protocolo.Trama
import kotlin.random.Random

/**
 * Lado Panel (lo que hacía el Nodo 2 con su consola), en Kotlin puro.
 *
 *  - [tick] (cada ~100-200 ms): envía el latido HB cada 1 s, vence los comandos sin ACK
 *    y detecta enlace perdido.
 *  - [procesarLinea]: entra una línea recibida (DATA o ACK).
 *  - [enviarComando]: encola un comando; solo hay uno en vuelo a la vez y se espera su ACK.
 *  - [enviarLinea] es la salida hacia el enlace (memoria hoy, Bluetooth después).
 *
 * El contador `seq` es uno solo para latidos y comandos, nunca vale 0 (para no confundirse
 * con `ACK,0,ERR,E01`) y da la vuelta de 65535 a 1.
 *
 * El Panel NO valida rangos: el Nodo es la autoridad. La interfaz usa [Reglas] para avisar
 * al usuario antes de enviar.
 *
 * Los métodos están sincronizados. Los callbacks se invocan dentro del bloqueo: no deben bloquearse.
 */
class PanelCliente(
    private val reloj: () -> Long,
    private val enviarLinea: (String) -> Unit,
    seqInicial: Int = Random.nextInt(1, Protocolo.SEQ_MAX + 1),
    /** Análisis de tramas: el estricto de la app o el de las placas ([Perfil.decodificador]). */
    private val decodificador: (String) -> Resultado = { Protocolo.decodificar(it) },
    /**
     * Perfil Placas, como el Nodo 2: el `seq` puede valer 0 (parte de [seqInicial], normalmente 0)
     * y da la vuelta de 65535 a 0, y el primer latido sale al segundo y no de inmediato.
     */
    private val comoPlacas: Boolean = false,
) : ClientePanel {
    companion object {
        const val T_ACK_MS = 2_000L
        /** Igual que el Nodo 2 del firmware: sin DATA por 20 s => enlace perdido. */
        const val T_ENLACE_PERDIDO_MS = 20_000L
        const val MAX_COLA = 8
    }

    init {
        val minimo = if (comoPlacas) 0 else 1
        require(seqInicial in minimo..Protocolo.SEQ_MAX) {
            "seqInicial debe estar entre $minimo y ${Protocolo.SEQ_MAX}"
        }
    }

    /** Se invoca por cada [EventoPanel]. */
    override var alEvento: (EventoPanel) -> Unit = {}

    private class Pendiente(val nombre: String, val valor: Int, val alTerminar: (ResultadoComando) -> Unit)
    private class EnVuelo(val seq: Int, val pendiente: Pendiente, val tEnvio: Long)

    private var seq = seqInicial
    private var cerrado = false
    private val cola = ArrayDeque<Pendiente>()
    private var enVuelo: EnVuelo? = null
    private var tUltimoLatido: Long? = if (comoPlacas) reloj() else null

    private var ultimoData: Trama.Data? = null
    private var tUltimaData = 0L
    private var enlaceOk = false
    private var ultimaSeqData: Int? = null
    private var dataRecibidas = 0
    private var dataPerdidas = 0
    private var invalidas = 0

    private var ultimaLatencia: Long? = null
    private var latenciaSuma = 0L
    private var latenciaN = 0
    private var tManualIni: Long? = null

    // ------------------------------------------------------------ API pública

    /**
     * Encola un comando. [alTerminar] recibe el resultado (aceptado, rechazado, sin respuesta…).
     * Lanza IllegalArgumentException si el nombre o el valor no se pueden representar en una trama.
     */
    @Synchronized
    override fun enviarComando(nombre: String, valor: Int, alTerminar: (ResultadoComando) -> Unit) {
        Trama.Cmd(1, nombre, valor)   // solo valida nombre y valor
        if (cerrado) {
            terminar(nombre, valor, null, ResultadoComando.Cancelado, alTerminar)
            return
        }
        if (cola.size >= MAX_COLA) {
            terminar(nombre, valor, null, ResultadoComando.ColaLlena, alTerminar)
            return
        }
        cola.addLast(Pendiente(nombre, valor, alTerminar))
        despachar()
    }

    /** Para el modo de pruebas: envía el texto tal cual (checksum malo, etc.). No espera ACK. */
    @Synchronized
    override fun enviarCrudo(linea: String) {
        if (!cerrado) enviarLinea(linea)
    }

    /** Para el modo de pruebas: envía el mismo comando dos veces seguidas (el segundo debe dar E04). */
    @Synchronized
    override fun enviarDuplicado(nombre: String, valor: Int) {
        if (cerrado) return
        val linea = Protocolo.codificar(Trama.Cmd(tomarSeq(), nombre, valor))
        enviarLinea(linea)
        enviarLinea(linea)
    }

    @Synchronized
    fun procesarLinea(linea: String) {
        if (cerrado) return
        when (val r = decodificador(linea)) {
            is Resultado.Invalida -> invalidas++
            is Resultado.Valida -> when (val t = r.trama) {
                is Trama.Data -> procesarData(t)
                is Trama.Ack -> procesarAck(t)
                is Trama.Hb, is Trama.Cmd -> Unit   // el Panel no los espera; el firmware los ignora
            }
        }
    }

    @Synchronized
    override fun tick() {
        if (cerrado) return
        val ahora = reloj()

        val ultimo = tUltimoLatido
        if (ultimo == null || ahora - ultimo >= Reglas.T_LATIDO_MS) {
            tUltimoLatido = ahora
            enviarLinea(Protocolo.codificar(Trama.Hb(tomarSeq())))
        }

        val v = enVuelo
        if (v != null && ahora - v.tEnvio > T_ACK_MS) {
            enVuelo = null
            terminar(v.pendiente.nombre, v.pendiente.valor, v.seq, ResultadoComando.SinRespuesta, v.pendiente.alTerminar)
            despachar()
        }

        if (enlaceOk && ahora - tUltimaData > T_ENLACE_PERDIDO_MS) {
            enlaceOk = false
            alEvento(EventoPanel.EnlacePerdido)
        }
    }

    /** Cierra la sesión: el comando en vuelo queda sin respuesta y los que esperaban, cancelados. */
    @Synchronized
    override fun cerrar() {
        if (cerrado) return
        cerrado = true
        val v = enVuelo
        enVuelo = null
        val esperando = cola.toList()
        cola.clear()
        if (v != null) {
            terminar(v.pendiente.nombre, v.pendiente.valor, v.seq, ResultadoComando.SinRespuesta, v.pendiente.alTerminar)
        }
        for (p in esperando) terminar(p.nombre, p.valor, null, ResultadoComando.Cancelado, p.alTerminar)
    }

    /**
     * El transporte se cayó (p. ej. Bluetooth desconectado): se cancelan los comandos y el enlace
     * se declara perdido de inmediato, sin esperar los 20 s sin DATA.
     */
    /**
     * El transporte se cortó, pero el enlace va a reintentar solo: el Panel NO se cierra.
     * El comando en vuelo queda sin respuesta (el Nodo pudo aplicarlo) y los que esperaban se cancelan:
     * no se aplican órdenes viejas al reconectar. Al llegar el próximo DATA, el enlace se restablece solo.
     */
    @Synchronized
    fun enlaceInterrumpido() {
        if (cerrado) return
        val v = enVuelo
        enVuelo = null
        val esperando = cola.toList()
        cola.clear()
        if (v != null) {
            terminar(v.pendiente.nombre, v.pendiente.valor, v.seq, ResultadoComando.SinRespuesta, v.pendiente.alTerminar)
        }
        for (p in esperando) terminar(p.nombre, p.valor, null, ResultadoComando.Cancelado, p.alTerminar)
        if (enlaceOk) {
            enlaceOk = false
            alEvento(EventoPanel.EnlacePerdido)
        }
    }

    @Synchronized
    fun enlaceCaido() {
        if (cerrado) return
        cerrar()
        if (enlaceOk) {
            enlaceOk = false
            alEvento(EventoPanel.EnlacePerdido)
        }
    }

    @Synchronized
    override fun estado(): EstadoPanel {
        val ahora = reloj()
        return EstadoPanel(
            data = ultimoData,
            msDesdeData = if (ultimoData != null) ahora - tUltimaData else null,
            enlaceOk = enlaceOk,
            ultimaLatenciaMs = ultimaLatencia,
            latenciaPromedioMs = if (latenciaN > 0) latenciaSuma / latenciaN else null,
            dataRecibidas = dataRecibidas,
            dataPerdidas = dataPerdidas,
            tramasInvalidas = invalidas,
            comandoEnVuelo = enVuelo != null,
            comandosEnCola = cola.size,
            manualRestanteMsEstimado = tManualIni?.let {
                (Reglas.T_MANUAL_MAX_MS - (ahora - it)).coerceAtLeast(0)
            },
        )
    }

    // ------------------------------------------------------------ comandos

    private fun tomarSeq(): Int {
        val s = seq
        seq = if (seq >= Protocolo.SEQ_MAX) (if (comoPlacas) 0 else 1) else seq + 1
        return s
    }

    /** Envía el siguiente comando si no hay uno en vuelo. */
    private fun despachar() {
        if (enVuelo != null) return
        val p = cola.removeFirstOrNull() ?: return
        val s = tomarSeq()
        // Se registra antes de enviar: con el enlace en memoria el ACK llega dentro de enviarLinea.
        enVuelo = EnVuelo(s, p, reloj())
        enviarLinea(Protocolo.codificar(Trama.Cmd(s, p.nombre, p.valor)))
    }

    private fun terminar(
        nombre: String,
        valor: Int,
        seq: Int?,
        resultado: ResultadoComando,
        alTerminar: (ResultadoComando) -> Unit,
    ) {
        alEvento(EventoPanel.ComandoTerminado(seq, nombre, valor, resultado))
        alTerminar(resultado)
    }

    private fun procesarAck(a: Trama.Ack) {
        val v = enVuelo
        if (v == null || v.seq != a.seq) {
            alEvento(EventoPanel.AckNoSolicitado(a))
            return
        }
        enVuelo = null
        val ahora = reloj()
        val latencia = ahora - v.tEnvio
        ultimaLatencia = latencia
        latenciaSuma += latencia
        latenciaN++

        val p = v.pendiente
        val resultado = if (a.error == null) {
            when (p.nombre) {
                // El Nodo empezó a contar el manual al recibir el comando: ~ mitad del viaje.
                Comandos.BOMBA -> tManualIni = ahora - latencia / 2
                Comandos.AUTO -> tManualIni = null
            }
            ResultadoComando.Aceptado(latencia)
        } else {
            ResultadoComando.Rechazado(a.error, latencia)
        }
        terminar(p.nombre, p.valor, v.seq, resultado, p.alTerminar)
        despachar()
    }

    // ------------------------------------------------------------ DATA

    private fun procesarData(d: Trama.Data) {
        val ahora = reloj()
        dataRecibidas++

        // Pérdidas = saltos hacia adelante del seq (con vuelta en 65535 -> 0).
        // Una repetición o un reinicio del Nodo (salto "hacia atrás") no cuenta como pérdida.
        ultimaSeqData?.let { previa ->
            val salto = (d.seq - (previa + 1)) and 0xFFFF
            if (salto < 32_768) dataPerdidas += salto
        }
        ultimaSeqData = d.seq

        val previo = ultimoData
        ultimoData = d
        tUltimaData = ahora

        if (!enlaceOk) {
            enlaceOk = true
            alEvento(EventoPanel.EnlaceEstablecido)
        }
        if (previo != null && previo.bomba != d.bomba) {
            alEvento(EventoPanel.BombaCambio(d.bomba))
        }
        if ((previo == null || previo.nivel >= Reglas.NIVEL_MIN_SECO) && d.nivel < Reglas.NIVEL_MIN_SECO) {
            alEvento(EventoPanel.NivelCritico(d.nivel))
        }
        if ((previo?.failsafe ?: false) != d.failsafe) {
            alEvento(if (d.failsafe) EventoPanel.FailSafeNodoActivado else EventoPanel.FailSafeNodoDesactivado)
        }

        if (!d.manual) tManualIni = null
        else if (tManualIni == null) tManualIni = ahora
    }
}
