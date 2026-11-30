package cl.inacap.acuaiot.datos

import cl.inacap.acuaiot.protocolo.Trama
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Repositorio en memoria con el mismo contrato que BaseDatos (lo más reciente primero). */
private class RepoHistorialMemoria : RepositorioHistorial {
    val lecturas = mutableListOf<Lectura>()
    val eventos = mutableListOf<Evento>()
    var recortes = 0

    override fun insertarLectura(l: Lectura) { lecturas += l }
    override fun insertarEvento(e: Evento) { eventos += e }
    override fun lecturas(limite: Int) = lecturas.asReversed().take(limite)
    override fun eventos(limite: Int) = eventos.asReversed().take(limite)
    override fun resumenLecturas() =
        if (lecturas.isEmpty()) ResumenLecturas(0, null, null, null)
        else ResumenLecturas(lecturas.size, lecturas.minOf { it.nivel }, lecturas.maxOf { it.nivel }, lecturas.map { it.nivel }.average())

    override fun recortar(maxLecturas: Int, maxEventos: Int) {
        recortes++
        while (lecturas.size > maxLecturas) lecturas.removeAt(0)
        while (eventos.size > maxEventos) eventos.removeAt(0)
    }
}

private fun data(seq: Int, nivel: Int, bomba: Boolean = false) =
    Trama.Data(seq, nivel, bomba, manual = false, uon = 70, uoff = 40, failsafe = false)

class HistorialTest {

    @Test
    fun `guarda una lectura con la hora del reloj y los datos de la trama`() {
        val repo = RepoHistorialMemoria()
        val h = Historial(repo, { 1_234L })
        assertTrue(h.alDato(data(1, 57, bomba = true)))
        assertEquals(listOf(Lectura(1_234L, 57, true, false, 70, 40, false)), repo.lecturas)
    }

    @Test
    fun `la misma trama vista varias veces se guarda una sola vez`() {
        val repo = RepoHistorialMemoria()
        val h = Historial(repo, { 0L })
        val d = data(1, 50)
        assertTrue(h.alDato(d))
        repeat(4) { assertFalse(h.alDato(d)) }     // el Panel revisa cada 200 ms; el DATA llega cada 1 s
        assertEquals(1, repo.lecturas.size)
    }

    @Test
    fun `dos tramas distintas con los mismos valores son dos lecturas`() {
        val repo = RepoHistorialMemoria()
        val h = Historial(repo, { 0L })
        assertTrue(h.alDato(data(1, 50)))
        assertTrue(h.alDato(data(1, 50)))
        assertEquals(2, repo.lecturas.size)
    }

    @Test
    fun `tras reiniciar vuelve a aceptar la ultima trama`() {
        val repo = RepoHistorialMemoria()
        val h = Historial(repo, { 0L })
        val d = data(1, 50)
        h.alDato(d)
        h.reiniciar()
        assertTrue(h.alDato(d))
    }

    @Test
    fun `guarda eventos con origen tipo y texto`() {
        val repo = RepoHistorialMemoria()
        var t = 10L
        val h = Historial(repo, { t })
        h.alEvento("Panel", "OK", "Bluetooth conectado")
        t = 20L
        h.alEvento("Nodo", "ERROR", "Rechazó una trama")
        assertEquals(
            listOf(Evento(20L, "Nodo", "ERROR", "Rechazó una trama"), Evento(10L, "Panel", "OK", "Bluetooth conectado")),
            repo.eventos(10),
        )
    }

    @Test
    fun `cada cierto numero de inserciones recorta lo mas antiguo`() {
        val repo = RepoHistorialMemoria()
        val h = Historial(repo, { 0L }, maxLecturas = 50, maxEventos = 10)
        repeat(Historial.CADA_RECORTE - 1) { h.alDato(data(it % 100, it % 101)) }
        assertEquals(0, repo.recortes)
        h.alEvento("Panel", "INFO", "x")                 // la inserción número CADA_RECORTE
        assertEquals(1, repo.recortes)
        assertEquals(50, repo.lecturas.size)
        assertEquals(1, repo.eventos.size)
        // Quedan las más recientes.
        assertEquals((Historial.CADA_RECORTE - 2) % 101, repo.lecturas(1).single().nivel)
    }
}
