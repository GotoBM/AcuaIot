package cl.inacap.acuaiot.nodo

import cl.inacap.acuaiot.protocolo.CodigoError
import cl.inacap.acuaiot.protocolo.Comandos
import cl.inacap.acuaiot.protocolo.Protocolo
import cl.inacap.acuaiot.protocolo.Reglas
import cl.inacap.acuaiot.protocolo.Resultado
import cl.inacap.acuaiot.protocolo.Trama

/**
 * Lógica del Nodo 1 (nodo1_sensor.ino) en Kotlin puro, sin Android ni corrutinas.
 *
 * Cómo se usa:
 *  - [fijarNivel]: el deslizador reemplaza al potenciómetro de A0.
 *  - [procesarLinea]: entra una línea recibida; devuelve el ACK a enviar (o null).
 *  - [tick]: se llama cada ~100-200 ms; devuelve el DATA cuando toca enviarlo (cada 1 s).
 *
 * [reloj] entrega milisegundos monótonos; en las pruebas es un reloj falso, así el
 * fail-safe de 15 s y el manual de 60 s se prueban sin esperar.
 *
 * Con [filtrarNivel] = false (perfil Seguro) hay dos diferencias con el firmware, a propósito:
 *  - Sin filtro exponencial: el deslizador ya entrega un valor limpio.
 *  - El control se evalúa en cada [tick] y no cada 200 ms.
 * Con [filtrarNivel] = true (perfil Placas) se replican la lectura cada 200 ms y el filtro.
 * Es seguro llamarlo desde varios hilos (los métodos están sincronizados);
 * [alEvento] se invoca dentro de ese bloqueo, así que no debe bloquearse.
 */
class NodoMotor(
    private val reloj: () -> Long,
    nivelInicial: Int = 50,
    /** Análisis de tramas: el estricto de la app o el de las placas ([Perfil.decodificador]). */
    private val decodificador: (String) -> Resultado = { Protocolo.decodificar(it) },
    /**
     * Perfil Placas: el nivel se lee cada 200 ms con el filtro exponencial 0,7 / 0,3 del firmware
     * (en vez de tomar el valor del deslizador al instante).
     */
    private val filtrarNivel: Boolean = false,
) {
    /** Se invoca por cada [EventoNodo]. */
    var alEvento: (EventoNodo) -> Unit = {}

    private var nivel = nivelInicial.coerceIn(0, 100)
    private var objetivo = nivel          // lo que marca el sensor (deslizador); el filtro lo sigue
    private var nivelF = -1f               // nivel filtrado; -1 = todavía no se leyó
    private var uon = Reglas.UON_DEF
    private var uoff = Reglas.UOFF_DEF
    private var bomba = false
    private var manual = false
    private var failsafe = false

    private val inicio = reloj()
    private var tReporte = inicio
    private var tLectura = inicio
    private var tUltimoRx = inicio      // período de gracia inicial, como el firmware
    private var tManualIni = inicio

    private var seqTx = 0
    private var ultimaSeqRx = 0
    private var hayRxSeq = false

    // ------------------------------------------------------------ API pública

    @Synchronized
    fun fijarNivel(valor: Int) {
        objetivo = valor.coerceIn(0, 100)
        if (!filtrarNivel) nivel = objetivo      // con filtro, el nivel lo actualiza la próxima lectura
    }

    @Synchronized
    fun estado(): EstadoNodo = EstadoNodo(
        nivel = nivel,
        bomba = bomba,
        manual = manual,
        uon = uon,
        uoff = uoff,
        failsafe = failsafe,
        manualRestanteMs = if (manual) {
            (Reglas.T_MANUAL_MAX_MS - (reloj() - tManualIni)).coerceAtLeast(0)
        } else null,
    )

    /** Procesa una línea recibida. Devuelve el ACK a enviar; null si no corresponde (latido válido). */
    @Synchronized
    fun procesarLinea(linea: String): Trama.Ack? = when (val r = decodificador(linea)) {
        is Resultado.Invalida -> {
            val seq = r.seq
            // Igual que el firmware: si el seq se alcanzó a leer, E04 va antes que E01.
            if (seq != null && esRepetida(seq)) rechazar(CodigoError.E04, seq, linea)
            else rechazar(CodigoError.E01, seq ?: 0, linea)
        }
        is Resultado.Valida -> procesarTrama(r.trama, linea)
    }

    /** Avanza el control y los vigilantes. Devuelve el DATA si pasó el período de reporte. */
    @Synchronized
    fun tick(): Trama.Data? {
        val ahora = reloj()
        if (filtrarNivel) {
            if (ahora - tLectura >= Reglas.T_LECTURA_MS) {
                tLectura = ahora
                leerNivel()
                actualizarControl()
            }
        } else {
            actualizarControl()
        }

        var reporte: Trama.Data? = null
        if (ahora - tReporte >= Reglas.T_REPORTE_MS) {
            tReporte = ahora
            reporte = Trama.Data(seqTx, nivel, bomba, manual, uon, uoff, failsafe)
            seqTx = if (seqTx == Protocolo.SEQ_MAX) 0 else seqTx + 1
        }

        vigilarEnlace(ahora)
        vigilarManual(ahora)
        return reporte
    }

    /**
     * Una línea recibida excedió el largo máximo (63 caracteres). Como el Nodo 1, responde
     * `ACK,0,ERR,E01` sin tocar el número de secuencia ni el vigilante de enlace.
     */
    @Synchronized
    fun lineaDemasiadoLarga(): Trama.Ack = rechazar(CodigoError.E01, 0, "(trama excede largo maximo)")

    // ------------------------------------------------------------ recepción

    private fun esRepetida(seq: Int) = hayRxSeq && seq == ultimaSeqRx

    private fun procesarTrama(t: Trama, linea: String): Trama.Ack? {
        if (esRepetida(t.seq)) return rechazar(CodigoError.E04, t.seq, linea)
        return when (t) {
            is Trama.Hb -> {
                ultimaSeqRx = t.seq
                hayRxSeq = true
                marcarRxValido()
                null                                    // los latidos no se confirman
            }
            is Trama.Cmd -> procesarCmd(t, linea)
            is Trama.Data, is Trama.Ack -> rechazar(CodigoError.E01, t.seq, linea)  // el Nodo no recibe estos
        }
    }

    private fun procesarCmd(c: Trama.Cmd, linea: String): Trama.Ack {
        // Como el firmware: el seq se registra aunque luego el comando sea rechazado.
        ultimaSeqRx = c.seq
        hayRxSeq = true

        when (c.nombre) {
            Comandos.UON -> {
                if (!Reglas.uonValido(c.valor, uoff)) return rechazar(CodigoError.E03, c.seq, linea)
                uon = c.valor
            }
            Comandos.UOFF -> {
                if (!Reglas.uoffValido(c.valor, uon)) return rechazar(CodigoError.E03, c.seq, linea)
                uoff = c.valor
            }
            Comandos.BOMBA -> {
                if (c.valor != 0 && c.valor != 1) return rechazar(CodigoError.E03, c.seq, linea)
                // Protección de marcha en seco, también con orden manual.
                if (c.valor == 1 && nivel < Reglas.NIVEL_MIN_SECO) {
                    return rechazar(CodigoError.E05, c.seq, linea)
                }
                manual = true
                tManualIni = reloj()
                fijarBomba(c.valor == 1)
            }
            Comandos.AUTO -> {
                if (c.valor != 1) return rechazar(CodigoError.E03, c.seq, linea)
                manual = false
            }
            else -> return rechazar(CodigoError.E02, c.seq, linea)
        }

        marcarRxValido()
        alEvento(EventoNodo.ComandoAceptado(c.seq, c.nombre, c.valor))
        return Trama.Ack(c.seq)
    }

    /** Un rechazo no renueva el vigilante de enlace: solo HB y comandos aceptados lo hacen. */
    private fun rechazar(error: CodigoError, seq: Int, linea: String): Trama.Ack {
        alEvento(EventoNodo.TramaRechazada(error, seq, linea.take(80)))
        return Trama.Ack(seq, error)
    }

    private fun marcarRxValido() {
        tUltimoRx = reloj()
        if (failsafe) {
            failsafe = false
            alEvento(EventoNodo.FailSafeDesactivado)
        }
    }

    // ------------------------------------------------------------ control y vigilantes

    /** Como `leerNivel()` del firmware: filtro exponencial en coma flotante de 32 bits, con redondeo. */
    private fun leerNivel() {
        val pct = objetivo.toFloat()
        nivelF = if (nivelF < 0f) pct else 0.7f * nivelF + 0.3f * pct
        nivel = (nivelF + 0.5f).toInt().coerceIn(0, 100)
    }

    private fun fijarBomba(encendida: Boolean) {
        if (encendida != bomba) {
            bomba = encendida
            alEvento(EventoNodo.BombaCambio(encendida))
        }
    }

    private fun actualizarControl() {
        var destino = bomba
        if (!manual) {                                  // automático con histéresis
            if (nivel >= uon) destino = true
            else if (nivel <= uoff) destino = false
        }
        if (nivel < Reglas.NIVEL_MIN_SECO) destino = false   // marcha en seco: prioridad máxima
        fijarBomba(destino)
    }

    /** Estado seguro: sin trama válida en 15 s se cancela el manual y se restauran los umbrales. */
    private fun vigilarEnlace(ahora: Long) {
        if (!failsafe && ahora - tUltimoRx > Reglas.T_FAILSAFE_MS) {
            failsafe = true
            manual = false
            uon = Reglas.UON_DEF
            uoff = Reglas.UOFF_DEF
            alEvento(EventoNodo.FailSafeActivado)
        }
    }

    /** El modo manual caduca: una orden remota no deja la bomba forzada para siempre. */
    private fun vigilarManual(ahora: Long) {
        if (manual && ahora - tManualIni > Reglas.T_MANUAL_MAX_MS) {
            manual = false
            alEvento(EventoNodo.ManualCaducado)
        }
    }
}
