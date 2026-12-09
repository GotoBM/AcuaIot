package cl.inacap.acuaiot.seguridad

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Firma HMAC-SHA256 entre la app y la placa ESP32 (EVA2). Kotlin/Java puro: se prueba en el PC.
 *
 * La placa no puede descifrar AES-GCM tan fácil como la app, pero sí calcular un HMAC con mbedTLS.
 * La firma no oculta el contenido: prueba que quien envía conoce la clave y que nada se alteró.
 *
 * Mensajes firmados (con prefijo distinto, así una firma de lectura no sirve como firma de comando):
 *  - Comando, app -> placa:  "CMD;" + contador + ";" + trama
 *  - Lectura, placa -> app:  "LEC;" + desafío + ";" + trama
 *
 * El desafío es un número aleatorio que la app inventa para cada consulta: así una lectura vieja,
 * grabada por alguien en la red, no sirve como respuesta a una consulta nueva (anti-reenvío).
 */
object Firma {
    private val azar = SecureRandom()

    /** Desafío nuevo para una consulta de lectura: 16 bytes al azar en hexadecimal (32 caracteres). */
    fun nuevoDesafio(): String = ByteArray(16).also { azar.nextBytes(it) }.joinToString("") { "%02x".format(it) }

    const val CLAVE_MIN = 8

    fun claveValida(clave: String): Boolean = clave.length in CLAVE_MIN..64 && clave.all { it.code in 33..126 }

    /** HMAC-SHA256 en hexadecimal en minúsculas (64 caracteres), igual que el firmware. */
    fun hmacHex(clave: ByteArray, mensaje: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(clave, "HmacSHA256"))
        return mac.doFinal(mensaje.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }

    /** Comparación en tiempo constante. */
    fun verificar(clave: ByteArray, mensaje: String, firma: String): Boolean =
        MessageDigest.isEqual(
            hmacHex(clave, mensaje).toByteArray(Charsets.US_ASCII),
            firma.lowercase().toByteArray(Charsets.US_ASCII),
        )

    fun mensajeComando(contador: Long, trama: String) = "CMD;$contador;$trama"
    fun mensajeLectura(desafio: String, trama: String) = "LEC;$desafio;$trama"
}
