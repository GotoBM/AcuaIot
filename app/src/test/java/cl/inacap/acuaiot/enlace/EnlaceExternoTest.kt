package cl.inacap.acuaiot.enlace

import cl.inacap.acuaiot.nodo.NodoMotor
import cl.inacap.acuaiot.panel.EventoPanel
import cl.inacap.acuaiot.panel.PanelCliente
import cl.inacap.acuaiot.panel.ResultadoComando
import cl.inacap.acuaiot.protocolo.CodigoError
import cl.inacap.acuaiot.protocolo.Comandos
import cl.inacap.acuaiot.seguridad.CanalCifrado
import cl.inacap.acuaiot.seguridad.Cripto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

// Estas pruebas usan sockets TCP reales en este computador (localhost) en lugar de Bluetooth.
// El enlace, el cifrado y los reintentos son exactamente los mismos que usa la app.

private class ConexionTcp(private val socket: Socket) : Conexion {
    override val entrada get() = socket.getInputStream()
    override val salida get() = socket.getOutputStream()
    override fun cerrar() = socket.close()
}

private class ServidorTcp(puerto: Int = 0) : ProveedorConexion {
    private val servidor = ServerSocket().apply {
        reuseAddress = true                      // para volver a escuchar en el mismo puerto
        bind(java.net.InetSocketAddress("127.0.0.1", puerto))
    }
    val puerto: Int get() = servidor.localPort
    override fun obtener(): Conexion = ConexionTcp(servidor.accept())
    override fun cerrar() = servidor.close()
}

private class ClienteTcp(private val puerto: Int) : ProveedorConexion {
    @Volatile
    private var socket: Socket? = null

    override fun obtener(): Conexion {
        val s = Socket("127.0.0.1", puerto)
        socket = s
        return ConexionTcp(s)
    }

    override fun cerrar() {
        socket?.close()
    }
}

private fun esperar(timeoutMs: Long = 5_000, condicion: () -> Boolean): Boolean {
    val limite = System.nanoTime() + timeoutMs * 1_000_000
    while (System.nanoTime() < limite) {
        if (condicion()) return true
        Thread.sleep(10)
    }
    return condicion()
}

/** Un extremo del enlace con lo que recibió y los estados por los que pasó. */
private class Extremo(proveedor: ProveedorConexion, canal: CanalCifrado, reintentar: Boolean) {
    val recibidas = CopyOnWriteArrayList<String>()
    val estados = CopyOnWriteArrayList<EstadoEnlace>()
    val enlace = EnlaceExterno(
        proveedor, canal, reintentar,
        alRecibir = { recibidas += it },
        alEstado = { estados += it },
        pausaReintentoMs = 20,
    )

    fun conectado() = estados.lastOrNull() == EstadoEnlace.Conectado
}

class EnlaceExternoTest {
    private val clave = Cripto.claveDesdeCodigo("123456", 1_000)

    @Test
    fun `una linea enviada llega descifrada al otro extremo y viceversa`() {
        val srv = ServidorTcp()
        val nodo = Extremo(srv, CanalCifrado.paraNodo(clave), reintentar = true)
        val panel = Extremo(ClienteTcp(srv.puerto), CanalCifrado.paraPanel(clave), reintentar = false)
        try {
            nodo.enlace.iniciar()
            panel.enlace.iniciar()
            assertTrue(esperar { nodo.conectado() && panel.conectado() })

            panel.enlace.enviar("\$HB,5*13")
            nodo.enlace.enviar("\$DATA,1*00")
            assertTrue(esperar { "\$HB,5*13" in nodo.recibidas && "\$DATA,1*00" in panel.recibidas })
        } finally {
            panel.enlace.cerrar()
            nodo.enlace.cerrar()
        }
    }

    @Test
    fun `con otro codigo de vinculacion no pasa ningun dato`() {
        val srv = ServidorTcp()
        val intruso = Cripto.claveDesdeCodigo("999999", 1_000)
        val nodo = Extremo(srv, CanalCifrado.paraNodo(clave), reintentar = true)
        val panel = Extremo(ClienteTcp(srv.puerto), CanalCifrado.paraPanel(intruso), reintentar = false)
        try {
            nodo.enlace.iniciar()
            panel.enlace.iniciar()
            assertTrue(esperar { nodo.conectado() && panel.conectado() })   // se conectan...

            panel.enlace.enviar("\$HB,5*13")
            nodo.enlace.enviar("\$DATA,1*00")
            assertTrue(esperar { nodo.enlace.descartadas >= 1 && panel.enlace.descartadas >= 1 })
            assertTrue(nodo.recibidas.isEmpty())                             // ...pero no pasa nada
            assertTrue(panel.recibidas.isEmpty())
        } finally {
            panel.enlace.cerrar()
            nodo.enlace.cerrar()
        }
    }

    @Test
    fun `una linea gigante se descarta y el enlace sigue funcionando`() {
        val srv = ServidorTcp()
        val nodo = Extremo(srv, CanalCifrado.paraNodo(clave), reintentar = true)
        val canalPanel = CanalCifrado.paraPanel(clave)
        var crudo: Socket? = null
        try {
            nodo.enlace.iniciar()
            val s = Socket("127.0.0.1", srv.puerto)
            crudo = s
            assertTrue(esperar { nodo.conectado() })

            val bytes = ("A".repeat(5_000) + "\n" + canalPanel.sellar("\$HB,5*13") + "\n").toByteArray()
            s.getOutputStream().write(bytes)
            s.getOutputStream().flush()

            assertTrue(esperar { "\$HB,5*13" in nodo.recibidas })
            assertTrue(nodo.enlace.descartadas >= 1)
        } finally {
            crudo?.close()
            nodo.enlace.cerrar()
        }
    }

    @Test
    fun `una linea que no es un sobre valido se descarta sin cortar el enlace`() {
        val srv = ServidorTcp()
        val nodo = Extremo(srv, CanalCifrado.paraNodo(clave), reintentar = true)
        val canalPanel = CanalCifrado.paraPanel(clave)
        var crudo: Socket? = null
        try {
            nodo.enlace.iniciar()
            val s = Socket("127.0.0.1", srv.puerto)
            crudo = s
            assertTrue(esperar { nodo.conectado() })
            s.getOutputStream().write(("basura\n!!!!\n" + canalPanel.sellar("\$HB,6*00") + "\n").toByteArray())
            s.getOutputStream().flush()
            assertTrue(esperar { "\$HB,6*00" in nodo.recibidas })
            assertEquals(2, nodo.enlace.descartadas)
        } finally {
            crudo?.close()
            nodo.enlace.cerrar()
        }
    }

    @Test
    fun `el servidor vuelve a esperar tras una desconexion y acepta a otro cliente`() {
        val srv = ServidorTcp()
        val nodo = Extremo(srv, CanalCifrado.paraNodo(clave), reintentar = true)
        val panel1 = Extremo(ClienteTcp(srv.puerto), CanalCifrado.paraPanel(clave), reintentar = false)
        val panel2 = Extremo(ClienteTcp(srv.puerto), CanalCifrado.paraPanel(clave), reintentar = false)
        try {
            nodo.enlace.iniciar()
            panel1.enlace.iniciar()
            assertTrue(esperar { nodo.conectado() && panel1.conectado() })

            panel1.enlace.cerrar()                                           // el Panel se va
            assertTrue(esperar { EstadoEnlace.Desconectado in nodo.estados })
            assertTrue(esperar { nodo.estados.last() == EstadoEnlace.Esperando })

            panel2.enlace.iniciar()                                          // otro Panel llega
            assertTrue(esperar { nodo.conectado() && panel2.conectado() })
            panel2.enlace.enviar("\$HB,7*00")
            assertTrue(esperar { "\$HB,7*00" in nodo.recibidas })

            assertEquals(
                listOf(
                    EstadoEnlace.Esperando, EstadoEnlace.Conectado, EstadoEnlace.Desconectado,
                    EstadoEnlace.Esperando, EstadoEnlace.Conectado,
                ),
                nodo.estados.toList(),
            )
        } finally {
            panel2.enlace.cerrar()
            nodo.enlace.cerrar()
        }
    }

    // ------------------------------------------------ reconexión automática del cliente (corrección EVA2)

    private fun clienteQueReintenta(puerto: Int): Pair<EnlaceExterno, CopyOnWriteArrayList<EstadoEnlace>> {
        val estados = CopyOnWriteArrayList<EstadoEnlace>()
        val enlace = EnlaceExterno(
            ClienteTcp(puerto), CanalCifrado.paraPanel(clave), reintentar = true,
            alRecibir = {}, alEstado = { estados += it },
            pausaReintentoMs = 20, pausaMaxMs = 80, esCliente = true,
        )
        return enlace to estados
    }

    @Test
    fun `el cliente reintenta con espera creciente hasta el tope`() {
        val libre = ServerSocket(0).use { it.localPort }
        val (panel, estados) = clienteQueReintenta(libre)
        try {
            panel.iniciar()
            assertTrue(esperar { estados.count { it is EstadoEnlace.Reintentando } >= 5 })
            val esperas = estados.filterIsInstance<EstadoEnlace.Reintentando>().map { it.enMs }
            assertEquals(listOf(20L, 40L, 80L, 80L, 80L), esperas.take(5))
            assertEquals(1, estados.count { it == EstadoEnlace.Conectando })   // no se repite en cada intento
            assertEquals(1, estados.count { it is EstadoEnlace.Error })        // el mismo error se informa una vez
        } finally {
            panel.cerrar()
        }
    }

    @Test
    fun `el cliente se reconecta solo cuando el Nodo vuelve`() {
        val srv1 = ServidorTcp()
        val nodo1 = Extremo(srv1, CanalCifrado.paraNodo(clave), reintentar = true)
        val (panel, estados) = clienteQueReintenta(srv1.puerto)
        val puerto = srv1.puerto
        var srv2: ServidorTcp? = null
        try {
            nodo1.enlace.iniciar()
            panel.iniciar()
            assertTrue(esperar { estados.lastOrNull() == EstadoEnlace.Conectado })

            nodo1.enlace.cerrar()                                            // el Nodo se apaga
            assertTrue(esperar { EstadoEnlace.Desconectado in estados })
            assertTrue(esperar { estados.lastOrNull() is EstadoEnlace.Reintentando })

            srv2 = ServidorTcp(puerto)                                       // el Nodo vuelve
            val nodo2 = Extremo(srv2, CanalCifrado.paraNodo(clave), reintentar = true)
            nodo2.enlace.iniciar()
            assertTrue(esperar { estados.lastOrNull() == EstadoEnlace.Conectado && nodo2.conectado() })
            panel.enviar("\$HB,9*00")
            assertTrue(esperar { "\$HB,9*00" in nodo2.recibidas })
            nodo2.enlace.cerrar()
        } finally {
            panel.cerrar()
            srv2?.cerrar()
        }
    }

    @Test
    fun `el cliente informa el error si nadie lo recibe y termina sin reintentar`() {
        val libre = ServerSocket(0).use { it.localPort }                     // puerto sin nadie escuchando
        val panel = Extremo(ClienteTcp(libre), CanalCifrado.paraPanel(clave), reintentar = false)
        try {
            panel.enlace.iniciar()
            assertTrue(esperar { panel.estados.any { it is EstadoEnlace.Error } })
            Thread.sleep(150)
            assertEquals(2, panel.estados.size)                              // Conectando, Error: no reintenta
            assertEquals(EstadoEnlace.Conectando, panel.estados[0])
        } finally {
            panel.enlace.cerrar()
        }
    }

    @Test
    fun `despues de cerrar no se informan mas estados`() {
        val srv = ServidorTcp()
        val nodo = Extremo(srv, CanalCifrado.paraNodo(clave), reintentar = true)
        nodo.enlace.iniciar()
        assertTrue(esperar { nodo.estados.isNotEmpty() })
        nodo.enlace.cerrar()
        Thread.sleep(150)
        val cantidad = nodo.estados.size
        Thread.sleep(200)
        assertEquals(cantidad, nodo.estados.size)
    }

    @Test
    fun `enviar sin conexion no falla`() {
        val srv = ServidorTcp()
        val nodo = Extremo(srv, CanalCifrado.paraNodo(clave), reintentar = true)
        try {
            nodo.enlace.iniciar()
            nodo.enlace.enviar("\$DATA,1*00")                                // nadie conectado todavia
            assertTrue(nodo.recibidas.isEmpty())
        } finally {
            nodo.enlace.cerrar()
        }
    }

    // ------------------------------------------------ Nodo y Panel reales de punta a punta

    @Test
    fun `el Panel controla al Nodo de punta a punta por un enlace cifrado`() {
        val reloj = { System.nanoTime() / 1_000_000 }
        val srv = ServidorTcp()

        val motor = NodoMotor(reloj, nivelInicial = 80)
        lateinit var enlaceNodo: EnlaceExterno
        val puente = PuenteNodo(motor) { enlaceNodo.enviar(it) }
        enlaceNodo = EnlaceExterno(
            srv, CanalCifrado.paraNodo(clave), reintentar = true,
            alRecibir = { puente.alRecibir(it) }, alEstado = {}, pausaReintentoMs = 20,
        )

        lateinit var enlacePanel: EnlaceExterno
        val panel = PanelCliente(reloj, { enlacePanel.enviar(it) })
        val eventos = CopyOnWriteArrayList<EventoPanel>()
        panel.alEvento = { eventos += it }
        enlacePanel = EnlaceExterno(
            ClienteTcp(srv.puerto), CanalCifrado.paraPanel(clave), reintentar = false,
            alRecibir = { panel.procesarLinea(it) },
            alEstado = { e -> if (e is EstadoEnlace.Desconectado || e is EstadoEnlace.Error) panel.enlaceCaido() },
            pausaReintentoMs = 20,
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

            // 1. El Panel recibe el estado del Nodo (el primer DATA sale al segundo).
            assertTrue(esperar { panel.estado().enlaceOk })
            val data = panel.estado().data!!
            assertEquals(80, data.nivel)
            assertTrue(data.bomba)                                           // 80 supera 70: AUTO la enciende

            // 2. Un comando valido se aplica y se confirma.
            val resultados = CopyOnWriteArrayList<ResultadoComando>()
            panel.enviarComando(Comandos.UON, 85) { resultados += it }
            assertTrue(esperar { resultados.size == 1 })
            assertTrue(resultados[0] is ResultadoComando.Aceptado)
            assertEquals(85, motor.estado().uon)

            // 3. Un comando fuera de rango lo rechaza el Nodo con E03.
            panel.enviarComando(Comandos.UON, 999) { resultados += it }
            assertTrue(esperar { resultados.size == 2 })
            val rechazo = resultados[1] as ResultadoComando.Rechazado
            assertEquals(CodigoError.E03, rechazo.error)
            assertEquals(85, motor.estado().uon)

            // 4. Si el Nodo se desconecta, el Panel lo sabe de inmediato (sin esperar 20 s).
            enlaceNodo.cerrar()
            assertTrue(esperar { !panel.estado().enlaceOk })
            assertTrue(EventoPanel.EnlacePerdido in eventos)
        } finally {
            parar.set(true)
            enlacePanel.cerrar()
            enlaceNodo.cerrar()
        }
    }
}
