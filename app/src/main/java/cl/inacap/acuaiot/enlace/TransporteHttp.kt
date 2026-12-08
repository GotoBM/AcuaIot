package cl.inacap.acuaiot.enlace

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Respuesta HTTP: código y cuerpo (también para 4xx: la placa responde un ACK con el error). */
data class RespuestaHttp(val codigo: Int, val cuerpo: String)

/** Una petición GET a la placa. Lanza IOException si no hay conexión (lo que activa la reconexión). */
fun interface TransporteHttp {
    @Throws(IOException::class)
    fun get(ruta: String, parametros: List<Pair<String, String>>): RespuestaHttp
}

/**
 * GET con HttpURLConnection, sin librerías externas. [base] es, por ejemplo, "http://192.168.4.1/".
 * Android solo permite HTTP sin TLS hacia las IP de res/xml/network_security_config.xml.
 * Se llama siempre fuera del hilo de la interfaz.
 */
class TransporteUrl(base: String, private val timeoutMs: Int = 3_000) : TransporteHttp {
    private val base = if (base.endsWith("/")) base else "$base/"

    override fun get(ruta: String, parametros: List<Pair<String, String>>): RespuestaHttp {
        val consulta = parametros.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, "UTF-8")}" }
        val url = URL(base + ruta + if (consulta.isEmpty()) "" else "?$consulta")
        val con = url.openConnection() as HttpURLConnection
        try {
            con.connectTimeout = timeoutMs
            con.readTimeout = timeoutMs
            con.useCaches = false
            val codigo = con.responseCode
            val flujo = if (codigo < 400) con.inputStream else con.errorStream
            // Las respuestas son una línea corta: se limita lo que se lee.
            val cuerpo = flujo?.bufferedReader()?.use { r ->
                val b = CharArray(MAX_CUERPO)
                var total = 0
                while (total < MAX_CUERPO) {
                    val n = r.read(b, total, MAX_CUERPO - total)
                    if (n < 0) break
                    total += n
                }
                String(b, 0, total)
            } ?: ""
            return RespuestaHttp(codigo, cuerpo)
        } finally {
            con.disconnect()
        }
    }

    companion object {
        private const val MAX_CUERPO = 512

        /** "http://" + host + opcional ":puerto" + opcional "/". Nada de rutas, usuario ni consulta. */
        private val FORMATO = Regex("^http://[A-Za-z0-9.-]{1,253}(:[0-9]{1,5})?/?$")

        fun urlValida(url: String): Boolean = FORMATO.matches(url.trim())
    }
}
