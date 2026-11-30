package cl.inacap.acuaiot.nodo

import cl.inacap.acuaiot.protocolo.CodigoError

/** Foto del estado del Nodo en un instante. */
data class EstadoNodo(
    val nivel: Int,
    val bomba: Boolean,
    val manual: Boolean,
    val uon: Int,
    val uoff: Int,
    val failsafe: Boolean,
    /** Milisegundos que le quedan al modo manual; null si está en AUTO. */
    val manualRestanteMs: Long?,
)

/** Cosas que pasan en el Nodo y que la app muestra, notifica o guarda. */
sealed interface EventoNodo {
    data class BombaCambio(val encendida: Boolean) : EventoNodo
    data class ComandoAceptado(val seq: Int, val nombre: String, val valor: Int) : EventoNodo
    data class TramaRechazada(val error: CodigoError, val seq: Int, val linea: String) : EventoNodo
    data object FailSafeActivado : EventoNodo
    data object FailSafeDesactivado : EventoNodo
    data object ManualCaducado : EventoNodo
}
