package cl.inacap.acuaiot.datos

import cl.inacap.acuaiot.protocolo.Trama

/** Una lectura del Nodo (trama DATA) tal como llegó al Panel, con la hora del teléfono. */
data class Lectura(
    val momento: Long,
    val nivel: Int,
    val bomba: Boolean,
    val manual: Boolean,
    val uon: Int,
    val uoff: Int,
    val failsafe: Boolean,
)

/** Una línea del registro de eventos (conexión, comandos, alertas). */
data class Evento(
    val momento: Long,
    val origen: String,
    /** Nombre de TipoRegistro: INFO, OK, AVISO o ERROR. */
    val tipo: String,
    val texto: String,
)

/** Resumen de todas las lecturas guardadas. */
data class ResumenLecturas(val total: Int, val nivelMin: Int?, val nivelMax: Int?, val nivelPromedio: Double?)

/**
 * Dónde se guarda el historial. La app usa SQLite ([BaseDatos]); las pruebas, una versión en memoria.
 * Las consultas devuelven lo más reciente primero.
 */
interface RepositorioHistorial {
    fun insertarLectura(l: Lectura)
    fun insertarEvento(e: Evento)
    fun lecturas(limite: Int): List<Lectura>
    fun eventos(limite: Int): List<Evento>
    fun resumenLecturas(): ResumenLecturas

    /** Deja solo las [maxLecturas] lecturas y los [maxEventos] eventos más recientes. */
    fun recortar(maxLecturas: Int, maxEventos: Int)
}

/**
 * Decide qué se guarda. Kotlin puro: el reloj y el repositorio se inyectan.
 *
 *  - El Panel revisa su estado cada 200 ms, pero el Nodo envía un DATA por segundo:
 *    una misma trama se guarda una sola vez (se compara la instancia, no el contenido,
 *    porque dos DATA seguidos pueden traer los mismos valores y ambos son lecturas reales).
 *  - Para que la base no crezca sin límite, cada [CADA_RECORTE] inserciones se borran
 *    las filas más antiguas (retención, ISO/IEC 27400: guardar solo lo necesario).
 *
 * No es seguro entre hilos: Sesion lo usa siempre desde un único hilo de escritura.
 */
class Historial(
    private val repo: RepositorioHistorial,
    private val reloj: () -> Long,
    private val maxLecturas: Int = MAX_LECTURAS,
    private val maxEventos: Int = MAX_EVENTOS,
) {
    companion object {
        const val MAX_LECTURAS = 20_000     // ~5,5 horas con un DATA por segundo
        const val MAX_EVENTOS = 2_000
        const val CADA_RECORTE = 200
    }

    private var ultimoDato: Trama.Data? = null
    private var inserciones = 0

    /** Guarda [d] si es una trama nueva. Devuelve true si la guardó. */
    fun alDato(d: Trama.Data): Boolean {
        if (d === ultimoDato) return false
        ultimoDato = d
        repo.insertarLectura(Lectura(reloj(), d.nivel, d.bomba, d.manual, d.uon, d.uoff, d.failsafe))
        contar()
        return true
    }

    fun alEvento(origen: String, tipo: String, texto: String) {
        repo.insertarEvento(Evento(reloj(), origen, tipo, texto))
        contar()
    }

    /** Al cambiar de conexión se olvida la última trama vista. */
    fun reiniciar() {
        ultimoDato = null
    }

    private fun contar() {
        if (++inserciones >= CADA_RECORTE) {
            inserciones = 0
            repo.recortar(maxLecturas, maxEventos)
        }
    }
}
