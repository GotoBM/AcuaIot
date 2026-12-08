package cl.inacap.acuaiot.panel

import cl.inacap.acuaiot.protocolo.CodigoError
import cl.inacap.acuaiot.protocolo.Trama

/** Cómo terminó un comando enviado por el Panel. */
sealed interface ResultadoComando {
    /** El Nodo respondió `ACK,seq,OK`. [latenciaMs] = tiempo entre el envío y el ACK. */
    data class Aceptado(val latenciaMs: Long) : ResultadoComando

    /** El Nodo respondió `ACK,seq,ERR,Exx`. */
    data class Rechazado(val error: CodigoError, val latenciaMs: Long) : ResultadoComando

    /**
     * No llegó ACK a tiempo. OJO: el Nodo pudo haber aplicado el comando igual;
     * la verdad la dice el siguiente DATA.
     */
    data object SinRespuesta : ResultadoComando

    /** Ya había demasiados comandos esperando. */
    data object ColaLlena : ResultadoComando

    /** El enlace se cerró antes de enviarlo (o mientras esperaba). */
    data object Cancelado : ResultadoComando

    /**
     * Esperó en la cola sin enlace más de [PanelHttp.CADUCIDAD_COMANDO_MS] y se descartó:
     * una orden vieja no debe aplicarse cuando la situación del estanque ya cambió.
     */
    data object Caducado : ResultadoComando
}

/** Foto de lo que el Panel sabe en un instante. */
data class EstadoPanel(
    /** Último DATA recibido; null si todavía no llega ninguno. */
    val data: Trama.Data?,
    val msDesdeData: Long?,
    val enlaceOk: Boolean,
    val ultimaLatenciaMs: Long?,
    val latenciaPromedioMs: Long?,
    val dataRecibidas: Int,
    /** Tramas DATA perdidas, estimadas por saltos del número de secuencia. */
    val dataPerdidas: Int,
    val tramasInvalidas: Int,
    val comandoEnVuelo: Boolean,
    val comandosEnCola: Int,
    /** Tiempo estimado que le queda al modo manual del Nodo (DATA solo dice si está en manual). */
    val manualRestanteMsEstimado: Long?,
) {
    val perdidaPorcentaje: Double
        get() = if (dataRecibidas + dataPerdidas == 0) 0.0
        else dataPerdidas * 100.0 / (dataRecibidas + dataPerdidas)
}

/** Cosas que pasan en el Panel y que la app muestra, notifica o guarda. */
sealed interface EventoPanel {
    data object EnlaceEstablecido : EventoPanel
    data object EnlacePerdido : EventoPanel

    /** El nivel cruzó por debajo del mínimo de marcha en seco (una vez por cruce). */
    data class NivelCritico(val nivel: Int) : EventoPanel

    data class BombaCambio(val encendida: Boolean) : EventoPanel
    data object FailSafeNodoActivado : EventoPanel
    data object FailSafeNodoDesactivado : EventoPanel

    /** [seq] es null si el comando nunca llegó a enviarse. */
    data class ComandoTerminado(
        val seq: Int?,
        val nombre: String,
        val valor: Int,
        val resultado: ResultadoComando,
    ) : EventoPanel

    /** Llegó un ACK que no corresponde al comando en espera (tardío, repetido o `ACK,0,ERR,E01`). */
    data class AckNoSolicitado(val ack: Trama.Ack) : EventoPanel
}
