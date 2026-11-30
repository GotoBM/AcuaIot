package cl.inacap.acuaiot.enlace

import cl.inacap.acuaiot.nodo.EventoNodo
import cl.inacap.acuaiot.nodo.NodoMotor
import cl.inacap.acuaiot.panel.EventoPanel
import cl.inacap.acuaiot.panel.PanelCliente
import cl.inacap.acuaiot.panel.ResultadoComando
import cl.inacap.acuaiot.protocolo.CodigoError
import cl.inacap.acuaiot.protocolo.Comandos
import cl.inacap.acuaiot.protocolo.Perfil
import cl.inacap.acuaiot.protocolo.Protocolo
import cl.inacap.acuaiot.protocolo.Trama
import cl.inacap.acuaiot.seguridad.CanalPlano
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

// Perfil Placas sobre sockets TCP reales en este computador (localhost): texto plano, sin cifrar.

private class ConexionTcpP(private val socket: Socket) : Conexion {
    override val entrada get() = socket.getInputStream()
    override val salida get() = socket.getOutputStream()
    override fun cerrar() = socket.close()
}

private class ServidorTcpP : ProveedorConexion {
    private val servidor = ServerSocket(0)
    val puerto: Int get() = servidor.localPort
    override fun obtener(): Conexion = ConexionTcpP(servidor.accept())
    override fun cerrar() = servidor.close()
}

private class ClienteTcpP(private val puerto: Int) : ProveedorConexion {
    @Volatile
    private var socket: Socket? = null

    override fun obtener(): Conexion {
        val s = Socket("127.0.0.1", puerto)
        socket = s
        return ConexionTcpP(s)
    }

    override fun cerrar() {
        socket?.close()
    }
}

private fun esperarP(timeoutMs: Long = 5_000, condicion: () -> Boolean): Boolean {
    val limite = System.nanoTime() + timeoutMs * 1_000_000
    while (System.nanoTime() < limite) {
        if (condicion()) return true
        Thread.sleep(10)
    }
    return condicion()
}

private fun lineaConCs(cuerpo: String) =
    "\$$cuerpo*" + Protocolo.checksum(cuerpo).toString(16).uppercase().padStart(2, '0')

class EnlacePlacasTest {

    /** Servidor plano con lo que recibe, los estados y las líneas largas detectadas. */
    private class Servidor(largoMax: Int = 63) {
        val srv = ServidorTcpP()
        val recibidas = CopyOnWriteArrayList<String>()
        val estados = CopyOnWriteArrayList<EstadoEnlace>()
        val largas = AtomicInteger()
        val enlace = EnlaceExterno(
            srv, CanalPlano, reintentar = true,
            alRecibir = { recibidas += it },
            alEstado = { estados += it },
            pausaReintentoMs = 20,
            largoMaxLinea = largoMax,
            alLineaLarga = { largas.incrementAndGet() },
        )

        fun conectado() = estados.lastOrNull() == EstadoEnlace.Conectado
    }

    @Test
    fun `en el cable viaja el texto plano terminado en CRLF como println`() {
        val s = Servidor()
        val cliente = Socket("127.0.0.1", s.srv.puerto)
        try {
            s.enlace.iniciar()
            assertTrue(esperarP { s.conectado() })
            s.enlace.enviar("\$HB,5*13")

            cliente.soTimeout = 3_000
            val bytes = cliente.getInputStream().readNBytes(10)
            assertEquals("\$HB,5*13\r\n", String(bytes, Charsets.ISO_8859_1))
        } finally {
            cliente.close()
            s.enlace.cerrar()
        }
    }

    @Test
    fun `las lineas planas llegan tal cual aunque terminen en LF o en CRLF`() {
        val s = Servidor()
        val cliente = Socket("127.0.0.1", s.srv.puerto)
        try {
            s.enlace.iniciar()
            assertTrue(esperarP { s.conectado() })
            cliente.getOutputStream().write("\$HB,5*13\n\$HB,6*00\r\n".toByteArray())
            cliente.getOutputStream().flush()
            assertTrue(esperarP { s.recibidas.size == 2 })
            assertEquals(listOf("\$HB,5*13", "\$HB,6*00"), s.recibidas.toList())
        } finally {
            cliente.close()
            s.enlace.cerrar()
        }
    }

    @Test
    fun `una linea de 63 caracteres pasa y una de 64 se descarta avisando`() {
        val s = Servidor(largoMax = 63)
        val cliente = Socket("127.0.0.1", s.srv.puerto)
        try {
            s.enlace.iniciar()
            assertTrue(esperarP { s.conectado() })
            val texto = "A".repeat(63) + "\n" + "B".repeat(64) + "\nOK\n"
            cliente.getOutputStream().write(texto.toByteArray())
            cliente.getOutputStream().flush()
            assertTrue(esperarP { s.recibidas.size == 2 })
            assertEquals(listOf("A".repeat(63), "OK"), s.recibidas.toList())
            assertEquals(1, s.largas.get())
            assertEquals(1, s.enlace.descartadas)
        } finally {
            cliente.close()
            s.enlace.cerrar()
        }
    }

    // ------------------------------------------------ Nodo y Panel con el perfil Placas

    @Test
    fun `el Nodo y el Panel con perfil Placas se comportan como los dos Arduino`() {
        val reloj = { System.nanoTime() / 1_000_000 }
        val perfil = Perfil.PLACAS
        val srv = ServidorTcpP()

        val motor = NodoMotor(reloj, nivelInicial = 80, decodificador = perfil.decodificador, filtrarNivel = true)
        val rechazos = CopyOnWriteArrayList<EventoNodo.TramaRechazada>()
        motor.alEvento = { if (it is EventoNodo.TramaRechazada) rechazos += it }
        lateinit var enlaceNodo: EnlaceExterno
        val puente = PuenteNodo(motor) { enlaceNodo.enviar(it) }
        enlaceNodo = EnlaceExterno(
            srv, CanalPlano, reintentar = true,
            alRecibir = { puente.alRecibir(it) }, alEstado = {}, pausaReintentoMs = 20,
            largoMaxLinea = perfil.largoMaxLinea, alLineaLarga = { puente.alLineaLarga() },
        )

        lateinit var enlacePanel: EnlaceExterno
        val panel = PanelCliente(
            reloj, { enlacePanel.enviar(it) }, seqInicial = 0,
            decodificador = perfil.decodificador, comoPlacas = true,
        )
        val eventos = CopyOnWriteArrayList<EventoPanel>()
        panel.alEvento = { eventos += it }
        enlacePanel = EnlaceExterno(
            ClienteTcpP(srv.puerto), CanalPlano, reintentar = false,
            alRecibir = { panel.procesarLinea(it) },
            alEstado = { e -> if (e is EstadoEnlace.Desconectado || e is EstadoEnlace.Error) panel.enlaceCaido() },
            pausaReintentoMs = 20, largoMaxLinea = perfil.largoMaxLinea,
        )

        val parar = AtomicBoolean(false)
        thread(isDaemon = true) {
            while (!parar.get()) {
                puente.tick()
                panel.tick()
                Thread.sleep(25)
            }
        }
        try {
            enlaceNodo.iniciar()
            enlacePanel.iniciar()

            // El Panel ve el estado del Nodo (el nivel de 80 enciende la bomba).
            assertTrue(esperarP { panel.estado().enlaceOk })
            assertEquals(80, panel.estado().data!!.nivel)
            assertTrue(panel.estado().data!!.bomba)

            // Un comando valido y uno fuera de rango (lo rechaza el Nodo, no el Panel).
            val res = CopyOnWriteArrayList<ResultadoComando>()
            panel.enviarComando(Comandos.UON, 85) { res += it }
            assertTrue(esperarP { res.size == 1 })
            assertTrue(res[0] is ResultadoComando.Aceptado)
            panel.enviarComando(Comandos.UON, 999) { res += it }
            assertTrue(esperarP { res.size == 2 })
            assertEquals(CodigoError.E03, (res[1] as ResultadoComando.Rechazado).error)

            // RAW con una linea gigante: el Nodo 1 responde ACK,0,ERR,E01.
            panel.enviarCrudo("A".repeat(100))
            assertTrue(esperarP { EventoPanel.AckNoSolicitado(Trama.Ack(0, CodigoError.E01)) in eventos })

            // RAW con un latido de campos vacios: la placa lo acepta, no hay rechazo ni ACK.
            val antes = rechazos.size
            panel.enviarCrudo(lineaConCs("HB,,40000"))
            Thread.sleep(300)
            assertEquals(antes, rechazos.size)

            // Rechazos del Nodo, en orden: E03 del comando y E01 de la linea larga.
            assertEquals(listOf(CodigoError.E03, CodigoError.E01), rechazos.map { it.error })

            // Si el Nodo se va, el Panel lo sabe de inmediato.
            enlaceNodo.cerrar()
            assertTrue(esperarP { !panel.estado().enlaceOk })
        } finally {
            parar.set(true)
            enlacePanel.cerrar()
            enlaceNodo.cerrar()
        }
    }
}
