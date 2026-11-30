package cl.inacap.acuaiot.enlace

import cl.inacap.acuaiot.seguridad.Canal
import java.io.IOException

/**
 * Enlace cifrado sobre una conexión real (Bluetooth o TCP). Una línea de texto por mensaje.
 *
 *  - Servidor ([reintentar] = true): espera una conexión, la atiende y, si se corta, vuelve a esperar.
 *  - Cliente ([reintentar] = false): se conecta una vez; si se corta, termina.
 *
 * Todo lo que entra se abre con [canal]; lo que no se puede abrir (código distinto, alterado,
 * basura) se descarta y se cuenta en [descartadas]. Los callbacks se invocan desde el hilo del enlace.
 * Todo lo que bloquea (aceptar, conectar, leer) ocurre en un hilo propio, nunca en el de la interfaz.
 */
class EnlaceExterno(
    private val proveedor: ProveedorConexion,
    private val canal: Canal,
    private val reintentar: Boolean,
    private val alRecibir: (String) -> Unit,
    private val alEstado: (EstadoEnlace) -> Unit,
    private val pausaReintentoMs: Long = 1_000L,
    /** Largo máximo de una línea recibida (con el canal plano de las placas: 63). */
    private val largoMaxLinea: Int = 512,
    /** Se invoca cuando llega una línea más larga que [largoMaxLinea] (el Nodo 1 responde E01). */
    private val alLineaLarga: () -> Unit = {},
) {
    @Volatile
    private var cerrado = false

    @Volatile
    private var conexion: Conexion? = null

    private var hilo: Thread? = null
    private val escritura = Any()

    @Volatile
    private var descartadasPropias = 0

    @Volatile
    private var lectorActual: LectorLineas? = null

    /** Mensajes descartados por no poder abrirse o por exceder el largo máximo. */
    val descartadas: Int get() = descartadasPropias + (lectorActual?.descartadas ?: 0)

    fun iniciar() {
        hilo = Thread({ ciclo() }, "enlace-externo").apply {
            isDaemon = true
            start()
        }
    }

    /** Cifra y envía una línea. Si no hay conexión no hace nada. */
    fun enviar(linea: String) {
        val c = conexion ?: return
        val datos = (canal.sellar(linea) + canal.terminador).toByteArray(Charsets.ISO_8859_1)
        try {
            synchronized(escritura) {
                c.salida.write(datos)
                c.salida.flush()
            }
        } catch (e: IOException) {
            cerrarSilencioso(c)       // el hilo de lectura lo nota y informa la desconexión
        }
    }

    fun cerrar() {
        cerrado = true
        conexion?.let { cerrarSilencioso(it) }
        try {
            proveedor.cerrar()
        } catch (e: Exception) {
            // ya estaba cerrado
        }
        hilo?.interrupt()
    }

    // ------------------------------------------------------------ hilo del enlace

    private fun ciclo() {
        var ultimoError: String? = null
        while (!cerrado) {
            informar(if (reintentar) EstadoEnlace.Esperando else EstadoEnlace.Conectando)
            val c = try {
                proveedor.obtener()
            } catch (e: Exception) {
                if (cerrado) break
                val mensaje = e.message ?: e.javaClass.simpleName
                if (mensaje != ultimoError) {     // un error repetido no se vuelve a informar
                    ultimoError = mensaje
                    informar(EstadoEnlace.Error(mensaje))
                }
                if (!reintentar || !dormir(pausaReintentoMs)) break
                continue
            }
            ultimoError = null
            if (cerrado) {
                cerrarSilencioso(c)
                break
            }
            conexion = c
            informar(EstadoEnlace.Conectado)
            atender(c)
            conexion = null
            cerrarSilencioso(c)
            if (cerrado) break
            informar(EstadoEnlace.Desconectado)
            if (!reintentar) break
        }
    }

    private fun atender(c: Conexion) {
        val lector = LectorLineas(c.entrada, largoMaxLinea) {
            try {
                alLineaLarga()
            } catch (e: RuntimeException) {
                // un fallo al responder no debe tumbar el enlace
            }
        }
        lectorActual = lector
        try {
            while (true) {
                val linea = lector.leer() ?: break
                val texto = canal.abrir(linea)
                if (texto == null) {
                    descartadasPropias++
                    continue
                }
                try {
                    alRecibir(texto)
                } catch (e: RuntimeException) {
                    descartadasPropias++     // un mensaje que rompe al receptor no debe tumbar el enlace
                }
            }
        } catch (e: IOException) {
            // desconexión
        } finally {
            descartadasPropias += lector.descartadas
            lectorActual = null
        }
    }

    private fun informar(e: EstadoEnlace) {
        if (!cerrado) alEstado(e)
    }

    private fun cerrarSilencioso(c: Conexion) {
        try {
            c.cerrar()
        } catch (e: Exception) {
            // ya estaba cerrada
        }
    }

    /** false si la espera fue interrumpida (se está cerrando). */
    private fun dormir(ms: Long): Boolean = try {
        Thread.sleep(ms)
        true
    } catch (e: InterruptedException) {
        false
    }
}
