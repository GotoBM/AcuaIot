package cl.inacap.acuaiot.enlace

import cl.inacap.acuaiot.nodo.NodoMotor
import cl.inacap.acuaiot.protocolo.Protocolo

/** Une el motor del Nodo con un enlace: lo que llega se procesa y las respuestas salen por [enviar]. */
class PuenteNodo(val motor: NodoMotor, private val enviar: (String) -> Unit) {

    /** Entra una línea (ya descifrada): el ACK, si corresponde, sale por [enviar]. */
    fun alRecibir(linea: String) {
        motor.procesarLinea(linea)?.let { enviar(Protocolo.codificar(it)) }
    }

    /** Llegó una línea más larga que el máximo: sale `ACK,0,ERR,E01`, como en el Nodo 1. */
    fun alLineaLarga() {
        enviar(Protocolo.codificar(motor.lineaDemasiadoLarga()))
    }

    /** Llamar cada ~100-200 ms: el DATA sale por [enviar] cuando toca. */
    fun tick() {
        motor.tick()?.let { enviar(Protocolo.codificar(it)) }
    }
}
