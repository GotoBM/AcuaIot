package cl.inacap.acuaiot.enlace

import cl.inacap.acuaiot.nodo.NodoMotor
import cl.inacap.acuaiot.panel.PanelCliente
import cl.inacap.acuaiot.protocolo.Perfil
import cl.inacap.acuaiot.protocolo.Protocolo
import kotlin.random.Random

/**
 * Conecta un [NodoMotor] y un [PanelCliente] dentro del mismo teléfono, sin Bluetooth.
 * Sirve para probar la lógica completa y para desarrollar las pantallas con un solo equipo.
 *
 *  - [retardoMs] = 0: las líneas llegan al instante (síncrono).
 *  - [retardoMs] > 0: cada línea tarda ese tiempo en cada sentido (se entrega en [tick]).
 *  - [cortarEnlace] / [restablecerEnlace]: simulan perder y recuperar la conexión.
 *
 * Quien lo use debe llamar a [tick] cada ~100-200 ms.
 * El Bluetooth real (paso 6) ocupa el mismo punto de unión: líneas de texto que entran y salen.
 */
class EnlaceMemoria(
    private val reloj: () -> Long,
    nivelInicial: Int = 50,
    seqInicialPanel: Int = Random.nextInt(1, Protocolo.SEQ_MAX + 1),
    retardoInicialMs: Long = 0,
    /** Perfil Placas: el Nodo y el Panel se comportan como los .ino (filtro, análisis de tramas, seq desde 0). */
    perfil: Perfil = Perfil.SEGURO,
) {
    private class Entrega(val cuando: Long, val haciaNodo: Boolean, val linea: String)

    private val pendientes = ArrayList<Entrega>()

    @Volatile
    var retardoMs: Long = retardoInicialMs

    @Volatile
    var cortado: Boolean = false
        private set

    val nodo = NodoMotor(reloj, nivelInicial, perfil.decodificador, filtrarNivel = perfil.comoPlacas)
    val panel = PanelCliente(
        reloj, { alNodo(it) },
        seqInicial = if (perfil.comoPlacas) 0 else seqInicialPanel,
        decodificador = perfil.decodificador,
        comoPlacas = perfil.comoPlacas,
    )

    fun cortarEnlace() {
        cortado = true
        synchronized(pendientes) { pendientes.clear() }   // lo que iba en camino se pierde
    }

    fun restablecerEnlace() {
        cortado = false
    }

    fun tick() {
        liberarVencidas()
        nodo.tick()?.let { alPanel(Protocolo.codificar(it)) }
        panel.tick()
    }

    // ------------------------------------------------------------ transporte

    private fun alNodo(linea: String) = entregar(Entrega(reloj() + retardoMs, true, linea))

    private fun alPanel(linea: String) = entregar(Entrega(reloj() + retardoMs, false, linea))

    private fun entregar(e: Entrega) {
        if (cortado) return
        if (retardoMs <= 0) despachar(e)
        else synchronized(pendientes) { pendientes.add(e) }
    }

    private fun despachar(e: Entrega) {
        if (cortado) return
        if (e.haciaNodo) {
            // El ACK se entrega después de soltar el bloqueo del Nodo.
            nodo.procesarLinea(e.linea)?.let { alPanel(Protocolo.codificar(it)) }
        } else {
            panel.procesarLinea(e.linea)
        }
    }

    private fun liberarVencidas() {
        val ahora = reloj()
        val vencidas = synchronized(pendientes) {
            val v = pendientes.filter { it.cuando <= ahora }
            pendientes.removeAll(v.toSet())
            v
        }
        vencidas.forEach { despachar(it) }
    }
}
