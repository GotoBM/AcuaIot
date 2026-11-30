package cl.inacap.acuaiot.seguridad

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Primitivas de seguridad, en Kotlin/Java puro (sin Android), así que se prueban en el PC.
 *
 *  - Contraseñas: PBKDF2-HMAC-SHA256 con sal aleatoria de 16 bytes. La contraseña nunca se guarda.
 *  - Enlace: clave AES-256 derivada del código de vinculación y cifrado AES-GCM por mensaje.
 *    GCM además detecta mensajes alterados.
 */
object Cripto {
    const val ITERACIONES = 120_000
    const val BYTES_SAL = 16
    const val LARGO_CODIGO = 6
    private const val BITS_HASH = 256
    private const val BYTES_IV = 12
    private const val BITS_ETIQUETA = 128

    // Sal fija y pública: es suficiente para la demostración (límite que se declara en el informe).
    private val SAL_CLAVE_ENLACE = "AcuaIoT-enlace-v1".toByteArray()

    private val azar = SecureRandom()

    fun nuevaSal(): ByteArray = ByteArray(BYTES_SAL).also { azar.nextBytes(it) }

    // ------------------------------------------------------------ contraseñas

    fun hash(clave: CharArray, sal: ByteArray, iteraciones: Int = ITERACIONES): ByteArray {
        val spec = PBEKeySpec(clave, sal, iteraciones, BITS_HASH)
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    /** Comparación en tiempo constante: no revela cuántos bytes coinciden. */
    fun verificar(
        clave: CharArray,
        sal: ByteArray,
        esperado: ByteArray,
        iteraciones: Int = ITERACIONES,
    ): Boolean = MessageDigest.isEqual(hash(clave, sal, iteraciones), esperado)

    // ------------------------------------------------------------ enlace

    /** El código de vinculación son exactamente 6 dígitos ASCII. */
    fun codigoValido(codigo: String): Boolean =
        codigo.length == LARGO_CODIGO && codigo.all { it in '0'..'9' }

    /** Clave AES-256 derivada del código que se escribe en ambos teléfonos. Es lenta a propósito. */
    fun claveDesdeCodigo(codigo: String, iteraciones: Int = ITERACIONES): SecretKey =
        SecretKeySpec(hash(codigo.toCharArray(), SAL_CLAVE_ENLACE, iteraciones), "AES")

    /**
     * AES-256-GCM con un IV aleatorio de 12 bytes por mensaje. Salida: Base64(IV + datos + etiqueta).
     * [aad] son datos asociados: no viajan cifrados, pero el descifrado falla si no coinciden.
     */
    fun cifrar(texto: String, clave: SecretKey, aad: ByteArray = ByteArray(0)): String {
        val iv = ByteArray(BYTES_IV).also { azar.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, clave, GCMParameterSpec(BITS_ETIQUETA, iv))
        cipher.updateAAD(aad)
        val cifrado = cipher.doFinal(texto.toByteArray(Charsets.UTF_8))
        return Base64.getEncoder().encodeToString(iv + cifrado)
    }

    /** Devuelve null (nunca lanza) si el mensaje es basura, fue alterado o la clave o el AAD no coinciden. */
    fun descifrar(linea: String, clave: SecretKey, aad: ByteArray = ByteArray(0)): String? {
        return try {
            val datos = Base64.getDecoder().decode(linea)
            if (datos.size < BYTES_IV + BITS_ETIQUETA / 8) return null
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, clave, GCMParameterSpec(BITS_ETIQUETA, datos, 0, BYTES_IV))
            cipher.updateAAD(aad)
            String(cipher.doFinal(datos, BYTES_IV, datos.size - BYTES_IV), Charsets.UTF_8)
        } catch (e: Exception) {
            null
        }
    }
}
