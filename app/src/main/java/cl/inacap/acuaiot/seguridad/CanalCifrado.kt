package cl.inacap.acuaiot.seguridad

import javax.crypto.SecretKey

/**
 * Cifra lo que se envía y abre lo que se recibe, con una clave compartida.
 *
 * Cada sentido lleva un AAD distinto ("N>P" o "P>N"): un mensaje que el Nodo envió no se puede
 * devolver al Nodo como si viniera del Panel (ataque de reflexión), ni al revés.
 */
class CanalCifrado private constructor(
    private val clave: SecretKey,
    private val aadEnvio: ByteArray,
    private val aadRecepcion: ByteArray,
) : Canal {
    override fun sellar(linea: String): String = Cripto.cifrar(linea, clave, aadEnvio)

    /** null si no se puede abrir (código distinto, mensaje alterado, reflejado o basura). */
    override fun abrir(sobre: String): String? = Cripto.descifrar(sobre, clave, aadRecepcion)

    companion object {
        private val NODO_A_PANEL = "AcuaIoT-v1|N>P".toByteArray()
        private val PANEL_A_NODO = "AcuaIoT-v1|P>N".toByteArray()

        fun paraNodo(clave: SecretKey) = CanalCifrado(clave, NODO_A_PANEL, PANEL_A_NODO)
        fun paraPanel(clave: SecretKey) = CanalCifrado(clave, PANEL_A_NODO, NODO_A_PANEL)
    }
}
