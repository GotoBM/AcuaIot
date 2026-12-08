package cl.inacap.acuaiot.enlace

import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.net.InetSocketAddress
import java.net.URLDecoder

/** TransporteUrl contra un servidor HTTP real en el PC (el del JDK). */
class TransporteUrlTest {
    private lateinit var servidor: HttpServer
    private var ultimaConsulta: String? = null

    @Before
    fun levantar() {
        servidor = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        servidor.createContext("/lectura") { ex ->
            val b = "\$DATA,1,50,0,0,70,40,0*00;abc\n".toByteArray()
            ex.sendResponseHeaders(200, b.size.toLong()); ex.responseBody.use { it.write(b) }
        }
        servidor.createContext("/cmd") { ex ->
            ultimaConsulta = ex.requestURI.rawQuery
            val b = "\$ACK,7,ERR,E06*00\n".toByteArray()
            ex.sendResponseHeaders(401, b.size.toLong()); ex.responseBody.use { it.write(b) }
        }
        servidor.start()
    }

    @After
    fun bajar() = servidor.stop(0)

    private fun base() = "http://127.0.0.1:${servidor.address.port}"

    @Test
    fun `lee una respuesta 200`() {
        val r = TransporteUrl(base()).get("lectura", emptyList())
        assertEquals(200, r.codigo)
        assertEquals("\$DATA,1,50,0,0,70,40,0*00;abc\n", r.cuerpo)
    }

    @Test
    fun `codifica los parametros y lee el cuerpo de una respuesta 401`() {
        val r = TransporteUrl(base() + "/").get("cmd", listOf("n" to "12", "trama" to "\$CMD,7,UON,55*1A", "sig" to "ab"))
        assertEquals(401, r.codigo)
        assertTrue(r.cuerpo.startsWith("\$ACK,7,ERR,E06"))
        val params = ultimaConsulta!!.split("&").associate {
            val (k, v) = it.split("=")
            k to URLDecoder.decode(v, "UTF-8")
        }
        assertEquals(mapOf("n" to "12", "trama" to "\$CMD,7,UON,55*1A", "sig" to "ab"), params)
    }

    @Test(expected = IOException::class)
    fun `sin servidor lanza IOException`() {
        val puerto = servidor.address.port
        servidor.stop(0)
        TransporteUrl("http://127.0.0.1:$puerto", timeoutMs = 500).get("lectura", emptyList())
    }

    @Test
    fun `valida el formato de la direccion`() {
        assertTrue(TransporteUrl.urlValida("http://192.168.4.1/"))
        assertTrue(TransporteUrl.urlValida("http://192.168.4.11"))
        assertTrue(TransporteUrl.urlValida("http://placa.local:8080/"))
        assertFalse(TransporteUrl.urlValida("https://192.168.4.1/"))
        assertFalse(TransporteUrl.urlValida("http://192.168.4.1/cmd?x=1"))
        assertFalse(TransporteUrl.urlValida("http://usuario@192.168.4.1/"))
        assertFalse(TransporteUrl.urlValida("192.168.4.1"))
    }
}
