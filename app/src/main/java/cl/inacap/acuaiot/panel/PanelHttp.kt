package cl.inacap.acuaiot.panel

import cl.inacap.acuaiot.enlace.RespuestaHttp
import cl.inacap.acuaiot.enlace.TransporteHttp
import cl.inacap.acuaiot.protocolo.Comandos
import cl.inacap.acuaiot.protocolo.Protocolo
import cl.inacap.acuaiot.protocolo.Reglas
import cl.inacap.acuaiot.protocolo.Resultado
import cl.inacap.acuaiot.protocolo.Trama
import cl.inacap.acuaiot.seguridad.Firma
import java.io.IOException
import kotlin.random.Random

/**
 * Lado Panel contra la placa ESP32 por Wi-Fi + HTTP (EVA2). Kotlin puro: el reloj, el transporte
 * y el contador se inyectan, así se prueba en el PC.
 *
 *  - Consulta `/lectura` cada [PERIODO_LECTURA_MS]. Cada lectura trae checksum y firma HMAC;
 *    si alguno falla, se descarta.
 *  - Envía los comandos a `/cmd` firmados con HMAC-SHA256 y con un contador [contador] que solo crece
 *    (la placa rechaza uno repetido o menor: anti-repetición).
 *  - Cada [PERIODO_LATIDO_MS] envía un latido HB firmado: mantiene a la placa fuera del fail-safe.
 *  - CONTINGENCIA: si la placa no responde, avisa (EnlacePerdido) y reintenta con espera creciente
 *    1 s, 2 s, 4 s… hasta [ESPERA_MAX_MS]. Los comandos quedan en cola y se envían al reconectar,
 *    salvo que lleven más de [CADUCIDAD_COMANDO_MS] esperando (estado seguro: no se aplican órdenes viejas).
 *
 * [tick] hace la entrada/salida (bloqueante, con tiempo máximo): se llama desde un hilo de fondo.
 * Los métodos están sincronizados; los callbacks se invocan dentro del bloqueo y no deben bloquearse.
 */
class PanelHttp(
    private val reloj: () -> Long,
    private val transporte: TransporteHttp,
    private val claveFirma: ByteArray,
    /** Base del contador anti-repetición. Con la hora, sigue creciendo aunque se reinicie la app. */
    private val contadorBase: () -> Long = { System.currentTimeMillis() },
    seqInicial: Int = Random.nextInt(1, Protocolo.SEQ_MAX + 1),
) : ClientePanel {
    companion object {
        const val PERIODO_LECTURA_MS = 1_000L
        const val PERIODO_LATIDO_MS = 5_000L
        const val ESPERA_MIN_MS = 1_000L
        const val ESPERA_MAX_MS = 30_000L
        const val CADUCIDAD_COMANDO_MS = Reglas.T_MANUAL_MAX_MS
        const val MAX_COLA = 8
    }

    init {
        require(seqInicial in 1..Protocolo.SEQ_MAX) { "seqInicial fuera de rango" }
    }

    override var alEvento: (EventoPanel) -> Unit = {}

    /** Línea de diagnóstico (Sesion la escribe en el log con el tag HZB, que lee Hertzbench). */
    var alTrafico: (String) -> Unit = {}

    private class Pendiente(
        val nombre: String,
        val valor: Int,
        val tCreado: Long,
        val alTerminar: (ResultadoComando) -> Unit,
    )

    private var cerrado = false
    private var seq = seqInicial
    private var contador = 0L
    private val cola = ArrayDeque<Pendiente>()

    private var enlaceOk = false
    private var tProximaLectura = 0L
    private var espera = ESPERA_MIN_MS
    private var tUltimoLatido: Long? = null   // null: latido en el próximo tick
    private var tUltimoExito: Long? = null

    private var ultimoData: Trama.Data? = null
    private var tUltimaData = 0L
    private var ultimaSeqData: Int? = null
    private var dataRecibidas = 0
    private var dataPerdidas = 0
    private var invalidas = 0
    private var ultimaLatencia: Long? = null
    private var latenciaSuma = 0L
    private var latenciaN = 0
    private var tManualIni: Long? = null

    /** Texto del estado del transporte para la pantalla. */
    @Volatile
    var textoEstado: String = "Conectando…"
        private set

    // ------------------------------------------------------------ API pública

    @Synchronized
    override fun enviarComando(nombre: String, valor: Int, alTerminar: (ResultadoComando) -> Unit) {
        Trama.Cmd(1, nombre, valor)   // solo valida nombre y valor
        when {
            cerrado -> terminar(nombre, valor, null, ResultadoComando.Cancelado, alTerminar)
            cola.size >= MAX_COLA -> terminar(nombre, valor, null, ResultadoComando.ColaLlena, alTerminar)
            else -> {
                cola.addLast(Pendiente(nombre, valor, reloj(), alTerminar))
                if (!enlaceOk) alTrafico("cmd $nombre=$valor en cola: sin enlace, se enviará al reconectar")
            }
        }
    }

    /** Modo de pruebas: la trama va tal cual, pero firmada (la placa debe responder E01). */
    @Synchronized
    override fun enviarCrudo(linea: String) {
        if (cerrado) return
        val r = enviarFirmado(linea, siguienteContador()) ?: return
        informarPrueba("crudo", r)
    }

    /** Modo de pruebas: el mismo comando con el mismo contador dos veces. El segundo debe dar 409 (E04). */
    @Synchronized
    override fun enviarDuplicado(nombre: String, valor: Int) {
        if (cerrado) return
        val trama = Protocolo.codificar(Trama.Cmd(tomarSeq(), nombre, valor))
        val n = siguienteContador()
        val r1 = enviarFirmado(trama, n) ?: return
        informarPrueba("original", r1)
        val r2 = enviarFirmado(trama, n) ?: return
        informarPrueba("repetido", r2)
    }

    /** Modo de pruebas: un comando con la firma alterada. Debe dar 401 (E06) y la placa no lo aplica. */
    @Synchronized
    fun enviarFirmaAlterada(nombre: String, valor: Int) {
        if (cerrado) return
        val trama = Protocolo.codificar(Trama.Cmd(tomarSeq(), nombre, valor))
        val n = siguienteContador()
        val buena = Firma.hmacHex(claveFirma, Firma.mensajeComando(n, trama))
        val mala = (if (buena[0] == '0') '1' else '0') + buena.substring(1)
        val r = pedir("cmd", listOf("n" to n.toString(), "trama" to trama, "sig" to mala)) ?: return
        informarPrueba("firma alterada", r)
    }

    @Synchronized
    override fun tick() {
        if (cerrado) return
        val ahora = reloj()
        caducar(ahora)
        if (ahora >= tProximaLectura) leer(ahora)
        if (!enlaceOk) return
        if (cola.isNotEmpty()) {
            enviarSiguiente()
        } else {
            val u = tUltimoLatido
            if (u == null || ahora - u >= PERIODO_LATIDO_MS) latido(ahora)
        }
    }

    @Synchronized
    override fun cerrar() {
        if (cerrado) return
        cerrado = true
        val pendientes = cola.toList()
        cola.clear()
        for (p in pendientes) terminar(p.nombre, p.valor, null, ResultadoComando.Cancelado, p.alTerminar)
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
            comandoEnVuelo = false,
            comandosEnCola = cola.size,
            manualRestanteMsEstimado = tManualIni?.let { (Reglas.T_MANUAL_MAX_MS - (ahora - it)).coerceAtLeast(0) },
        )
    }

    // ------------------------------------------------------------ lecturas y contingencia

    private fun leer(ahora: Long) {
        // Desafío nuevo en cada consulta: la placa lo firma junto con el dato (anti-reenvío).
        val desafio = Firma.nuevoDesafio()
        val r = pedir("lectura", listOf("r" to desafio)) ?: return
        tProximaLectura = ahora + PERIODO_LECTURA_MS
        val linea = r.cuerpo.trim()
        val corte = linea.lastIndexOf(';')
        if (r.codigo != 200 || corte < 0) {
            invalida("lectura inválida (HTTP ${r.codigo})")
            return
        }
        val trama = linea.substring(0, corte)
        val firma = linea.substring(corte + 1)
        if (!Firma.verificar(claveFirma, Firma.mensajeLectura(desafio, trama), firma)) {
            invalida("lectura RECHAZADA: firma inválida (¿clave distinta o lectura reenviada?)")
            return
        }
        val d = (Protocolo.decodificar(trama) as? Resultado.Valida)?.trama as? Trama.Data
        if (d == null) {
            invalida("lectura RECHAZADA: formato o checksum")
            return
        }
        exito(ahora)
        procesarData(d, ahora)
        alTrafico("lectura nivel=${d.nivel} bomba=${if (d.bomba) "ON" else "OFF"} guardada")
    }

    /** La placa respondió algo no confiable. Si dura [PanelCliente.T_ENLACE_PERDIDO_MS], el enlace se da por perdido. */
    private fun invalida(motivo: String) {
        invalidas++
        alTrafico(motivo)
        val ultimo = tUltimoExito
        if (enlaceOk && ultimo != null && reloj() - ultimo > PanelCliente.T_ENLACE_PERDIDO_MS) {
            enlaceOk = false
            textoEstado = "Sin datos válidos de la placa"
            alEvento(EventoPanel.EnlacePerdido)
        }
    }

    private fun exito(ahora: Long) {
        tUltimoExito = ahora
        espera = ESPERA_MIN_MS
        textoEstado = "Conectado"
        if (!enlaceOk) {
            enlaceOk = true
            tUltimoLatido = null   // latido de inmediato: saca a la placa del fail-safe
            alEvento(EventoPanel.EnlaceEstablecido)
        }
    }

    /** No hubo respuesta: aviso y reintento con espera creciente (plan de contingencia). */
    private fun fallo(motivo: String?) {
        val ahora = reloj()
        if (enlaceOk) {
            enlaceOk = false
            alEvento(EventoPanel.EnlacePerdido)
        }
        tProximaLectura = ahora + espera
        textoEstado = "Reconectando… (nuevo intento en ${espera / 1000} s)"
        alTrafico("sin respuesta de la placa (${motivo ?: "error de red"}); reintento en ${espera} ms")
        espera = minOf(espera * 2, ESPERA_MAX_MS)
    }

    private fun procesarData(d: Trama.Data, ahora: Long) {
        dataRecibidas++
        ultimaSeqData?.let { previa ->
            val salto = (d.seq - (previa + 1)) and 0xFFFF
            if (salto < 32_768) dataPerdidas += salto
        }
        ultimaSeqData = d.seq
        val previo = ultimoData
        ultimoData = d
        tUltimaData = ahora
        if (previo != null && previo.bomba != d.bomba) alEvento(EventoPanel.BombaCambio(d.bomba))
        if ((previo == null || previo.nivel >= Reglas.NIVEL_MIN_SECO) && d.nivel < Reglas.NIVEL_MIN_SECO) {
            alEvento(EventoPanel.NivelCritico(d.nivel))
        }
        if ((previo?.failsafe ?: false) != d.failsafe) {
            alEvento(if (d.failsafe) EventoPanel.FailSafeNodoActivado else EventoPanel.FailSafeNodoDesactivado)
        }
        if (!d.manual) tManualIni = null else if (tManualIni == null) tManualIni = ahora
    }

    // ------------------------------------------------------------ comandos

    private fun caducar(ahora: Long) {
        while (true) {
            val p = cola.firstOrNull() ?: return
            if (ahora - p.tCreado <= CADUCIDAD_COMANDO_MS) return
            cola.removeFirst()
            alTrafico("cmd ${p.nombre}=${p.valor} caducado: esperó más de ${CADUCIDAD_COMANDO_MS / 1000} s sin enlace")
            terminar(p.nombre, p.valor, null, ResultadoComando.Caducado, p.alTerminar)
        }
    }

    private fun enviarSiguiente() {
        val p = cola.first()
        val s = tomarSeq()
        val trama = Protocolo.codificar(Trama.Cmd(s, p.nombre, p.valor))
        val t0 = reloj()
        // Sin respuesta: el comando se queda en la cola y se reintenta al reconectar.
        val r = enviarFirmado(trama, siguienteContador()) ?: return
        cola.removeFirst()
        val latencia = reloj() - t0
        val ack = leerAck(r.cuerpo)
        alTrafico("cmd ${p.nombre}=${p.valor} -> ${r.codigo} ${ack?.let { describir(it) } ?: r.cuerpo.trim()}")

        val resultado = when {
            ack == null || ack.seq != s -> ResultadoComando.SinRespuesta
            ack.error == null && r.codigo == 200 -> {
                ultimaLatencia = latencia
                latenciaSuma += latencia
                latenciaN++
                when (p.nombre) {
                    Comandos.BOMBA -> tManualIni = reloj()
                    Comandos.AUTO -> tManualIni = null
                }
                ResultadoComando.Aceptado(latencia)
            }
            ack.error != null -> ResultadoComando.Rechazado(ack.error, latencia)
            else -> ResultadoComando.SinRespuesta
        }
        terminar(p.nombre, p.valor, s, resultado, p.alTerminar)
    }

    private fun latido(ahora: Long) {
        tUltimoLatido = ahora
        val r = enviarFirmado(Protocolo.codificar(Trama.Hb(tomarSeq())), siguienteContador()) ?: return
        if (r.codigo != 200) alTrafico("latido -> ${r.codigo} ${r.cuerpo.trim()}")
    }

    private fun enviarFirmado(trama: String, n: Long): RespuestaHttp? {
        val firma = Firma.hmacHex(claveFirma, Firma.mensajeComando(n, trama))
        return pedir("cmd", listOf("n" to n.toString(), "trama" to trama, "sig" to firma))
    }

    /** Hace la petición; si no hay respuesta, activa la contingencia y devuelve null. */
    private fun pedir(ruta: String, parametros: List<Pair<String, String>>): RespuestaHttp? =
        try {
            transporte.get(ruta, parametros)
        } catch (e: IOException) {
            fallo(e.message)
            null
        }

    private fun informarPrueba(nombre: String, r: RespuestaHttp) {
        val ack = leerAck(r.cuerpo)
        alTrafico("cmd $nombre -> ${r.codigo} ${ack?.let { describir(it) } ?: r.cuerpo.trim()}")
        if (ack != null) alEvento(EventoPanel.AckNoSolicitado(ack))
    }

    private fun leerAck(cuerpo: String): Trama.Ack? =
        (Protocolo.decodificar(cuerpo.trim()) as? Resultado.Valida)?.trama as? Trama.Ack

    private fun describir(a: Trama.Ack) = if (a.error == null) "ACK OK" else "ACK ERR ${a.error.codigo}"

    private fun siguienteContador(): Long {
        contador = maxOf(contadorBase(), contador + 1)
        return contador
    }

    private fun tomarSeq(): Int {
        val s = seq
        seq = if (seq >= Protocolo.SEQ_MAX) 1 else seq + 1
        return s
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
}
