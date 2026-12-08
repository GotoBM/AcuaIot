package cl.inacap.acuaiot.enlace

import cl.inacap.acuaiot.seguridad.Canal
import java.io.IOException

/**
 * Enlace cifrado sobre una conexión real (Bluetooth o TCP). Una línea de texto por mensaje.
 *
 *  - Servidor ([esCliente] = false): espera una conexión, la atiende y, si se corta, vuelve a esperar.
 *  - Cliente ([esCliente] = true): se conecta. Con [reintentar] = true, si no puede conectarse o la
 *    conexión se corta, reintenta solo con espera creciente: [pausaReintentoMs], el doble, … hasta
 *    [pausaMaxMs] (plan de contingencia). Con [reintentar] = false termina.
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
    /** Tope de la espera creciente entre reintentos. Igual a [pausaReintentoMs]: espera fija. */
    private val pausaMaxMs: Long = pausaReintentoMs,
    /** Cliente (se conecta) o servidor (espera). Por defecto, el servidor es el que reintenta. */
    private val esCliente: Boolean = !reintentar,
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
        var espera = pausaReintentoMs
        var anunciar = true
        while (!cerrado) {
            // En los reintentos del cliente el estado ya dice "Reconectando…": no se repite "Conectando…".
            if (anunciar || !esCliente) informar(if (esCliente) EstadoEnlace.Conectando else EstadoEnlace.Esperando)
            anunciar = false
            val c = try {
                proveedor.obtener()
            } catch (e: Exception) {
                if (cerrado) break
                val mensaje = e.message ?: e.javaClass.simpleName
                if (mensaje != ultimoError) {     // un error repetido no se vuelve a informar
                    ultimoError = mensaje
                    informar(EstadoEnlace.Error(mensaje))
                }
                if (!reintentar || !reintentarTras(espera)) break
                espera = minOf(espera * 2, pausaMaxMs)
                continue
            }
            ultimoError = null
            espera = pausaReintentoMs
            anunciar = true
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
            if (esCliente && !reintentarTras(espera)) break
        }
    }

    /** Informa cuándo será el próximo intento y espera. false si se está cerrando. */
    private fun reintentarTras(ms: Long): Boolean {
        if (esCliente) informar(EstadoEnlace.Reintentando(ms))
        return dormir(ms)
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
