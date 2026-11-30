package cl.inacap.acuaiot.seguridad

import cl.inacap.acuaiot.datos.RepositorioUsuarios
import cl.inacap.acuaiot.datos.Usuario
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private class RepoMemoria : RepositorioUsuarios {
    val usuarios = linkedMapOf<String, Usuario>()
    override fun hayUsuarios() = usuarios.isNotEmpty()
    override fun buscar(nombre: String) = usuarios[nombre]
    override fun insertar(usuario: Usuario): Boolean {
        if (usuario.nombre in usuarios) return false
        usuarios[usuario.nombre] = usuario
        return true
    }
}

/** Autenticador con reloj falso y pocas iteraciones (las pruebas no necesitan el costo real). */
private class Banco {
    var t = 1_000L
    val repo = RepoMemoria()
    val auth = Autenticador(repo, { t }, iteraciones = 1_000)

    fun reg(u: String, c: String) = auth.registrar(u, c.toCharArray())
    fun login(u: String, c: String) = auth.autenticar(u, c.toCharArray())
}

private const val CLAVE = "clave-segura-1"

class AutenticadorTest {

    private fun incorrecta(restantes: Int) =
        ResultadoAuth.Rechazo(Motivo.CREDENCIALES_INCORRECTAS, intentosRestantes = restantes)

    private fun bloqueado(segundos: Int) = ResultadoAuth.Rechazo(Motivo.BLOQUEADO, segundosEspera = segundos)

    // ------------------------------------------------ registro y roles (P8, P10)

    @Test
    fun `el primer usuario es operador y los siguientes observadores`() {
        val b = Banco()
        assertEquals(ResultadoAuth.Exito("ana", Roles.OPERADOR), b.reg("ana", CLAVE))
        assertEquals(ResultadoAuth.Exito("beto", Roles.OBSERVADOR), b.reg("beto", "otra-clave-22"))
        assertEquals(ResultadoAuth.Exito("carla", Roles.OBSERVADOR), b.reg("carla", "tercera-clave-3"))
    }

    @Test
    fun `los nombres se normalizan sin distinguir mayusculas ni espacios`() {
        val b = Banco()
        assertEquals(ResultadoAuth.Exito("ana", Roles.OPERADOR), b.reg("  Ana ", CLAVE))
        assertEquals(ResultadoAuth.Rechazo(Motivo.USUARIO_EXISTENTE), b.reg("ANA", "otra-clave-22"))
        assertEquals(ResultadoAuth.Exito("ana", Roles.OPERADOR), b.login("ANA", CLAVE))
    }

    @Test
    fun `rechaza nombres de usuario no validos`() {
        val b = Banco()
        for (n in listOf("", "ab", "a b", "ana!", "a".repeat(21), "ñandú", "ana/../x")) {
            assertEquals(ResultadoAuth.Rechazo(Motivo.USUARIO_INVALIDO), b.reg(n, CLAVE))
        }
        assertEquals(ResultadoAuth.Exito("ab.c-d_9", Roles.OPERADOR), b.reg("ab.c-d_9", CLAVE))
        assertEquals(1, b.repo.usuarios.size)               // los rechazados no se guardaron
    }

    @Test
    fun `la contrasena debe tener entre 8 y 128 caracteres`() {
        val b = Banco()
        assertEquals(ResultadoAuth.Rechazo(Motivo.CLAVE_CORTA), b.reg("ana", "1234567"))
        assertEquals(ResultadoAuth.Rechazo(Motivo.CLAVE_LARGA), b.reg("ana", "x".repeat(129)))
        assertEquals(0, b.repo.usuarios.size)
        assertEquals(ResultadoAuth.Exito("ana", Roles.OPERADOR), b.reg("ana", "12345678"))
        assertEquals(ResultadoAuth.Exito("beto", Roles.OBSERVADOR), b.reg("beto", "x".repeat(128)))
    }

    @Test
    fun `un registro rechazado no consume el rol de operador`() {
        val b = Banco()
        b.reg("ana", "corta")
        assertEquals(ResultadoAuth.Exito("beto", Roles.OPERADOR), b.reg("beto", CLAVE))
    }

    // ------------------------------------------------ inicio de sesión

    @Test
    fun `inicia sesion con la clave correcta y devuelve el rol`() {
        val b = Banco()
        b.reg("ana", CLAVE)
        b.reg("beto", "otra-clave-22")
        assertEquals(ResultadoAuth.Exito("ana", Roles.OPERADOR), b.login("ana", CLAVE))
        assertEquals(ResultadoAuth.Exito("beto", Roles.OBSERVADOR), b.login("beto", "otra-clave-22"))
    }

    @Test
    fun `una clave incorrecta informa los intentos que quedan`() {
        val b = Banco()
        b.reg("ana", CLAVE)
        assertEquals(incorrecta(4), b.login("ana", "mala"))
        assertEquals(incorrecta(3), b.login("ana", "mala"))
    }

    @Test
    fun `un usuario inexistente recibe la misma respuesta que una clave incorrecta`() {
        val b = Banco()
        b.reg("ana", CLAVE)
        assertEquals(b.login("ana", "mala"), b.login("fantasma", "mala"))
    }

    // ------------------------------------------------ bloqueo (P9)

    @Test
    fun `cinco fallos bloquean 30 segundos aun con la clave correcta`() {
        val b = Banco()
        b.reg("ana", CLAVE)
        assertEquals(incorrecta(4), b.login("ana", "mala"))
        assertEquals(incorrecta(3), b.login("ana", "mala"))
        assertEquals(incorrecta(2), b.login("ana", "mala"))
        assertEquals(incorrecta(1), b.login("ana", "mala"))
        assertEquals(bloqueado(30), b.login("ana", "mala"))           // el quinto fallo bloquea

        assertEquals(bloqueado(30), b.login("ana", CLAVE))             // con la correcta tambien
        b.t += 29_999
        assertEquals(bloqueado(1), b.login("ana", CLAVE))              // falta 1 ms: se muestra 1 s
        b.t += 1
        assertEquals(ResultadoAuth.Exito("ana", Roles.OPERADOR), b.login("ana", CLAVE))
    }

    @Test
    fun `al terminar el bloqueo el contador parte de cero`() {
        val b = Banco()
        b.reg("ana", CLAVE)
        repeat(5) { b.login("ana", "mala") }
        b.t += 30_000
        assertEquals(incorrecta(4), b.login("ana", "mala"))
    }

    @Test
    fun `un inicio de sesion correcto reinicia los fallos`() {
        val b = Banco()
        b.reg("ana", CLAVE)
        repeat(3) { b.login("ana", "mala") }
        assertTrue(b.login("ana", CLAVE) is ResultadoAuth.Exito)
        assertEquals(incorrecta(4), b.login("ana", "mala"))
    }

    @Test
    fun `el bloqueo es por usuario`() {
        val b = Banco()
        b.reg("ana", CLAVE)
        b.reg("beto", "otra-clave-22")
        repeat(5) { b.login("ana", "mala") }
        assertEquals(ResultadoAuth.Exito("beto", Roles.OBSERVADOR), b.login("beto", "otra-clave-22"))
    }

    @Test
    fun `tambien se bloquea un usuario inexistente para no revelar cuales existen`() {
        val b = Banco()
        repeat(4) { b.login("fantasma", "mala") }
        assertEquals(bloqueado(30), b.login("fantasma", "mala"))
    }

    // ------------------------------------------------ almacenamiento (P14)

    @Test
    fun `solo se guardan la sal y el resumen nunca la contrasena`() {
        val b = Banco()
        b.reg("ana", CLAVE)
        val u = b.repo.usuarios["ana"]!!
        assertEquals(16, u.sal.size)
        assertEquals(32, u.hash.size)
        assertEquals(1_000, u.iteraciones)
        assertFalse(u.hash.contentEquals(CLAVE.toByteArray()))
        assertFalse(String(u.hash, Charsets.ISO_8859_1).contains(CLAVE))
    }

    @Test
    fun `la misma contrasena en dos usuarios da sal y resumen distintos`() {
        val b = Banco()
        b.reg("ana", CLAVE)
        b.reg("beto", CLAVE)
        val a = b.repo.usuarios["ana"]!!
        val c = b.repo.usuarios["beto"]!!
        assertFalse(a.sal.contentEquals(c.sal))
        assertFalse(a.hash.contentEquals(c.hash))
    }

    @Test
    fun `los arreglos de contrasena se borran despues de usarlos`() {
        val b = Banco()
        val registro = CLAVE.toCharArray()
        b.auth.registrar("ana", registro)
        assertTrue(registro.all { it == '\u0000' })

        val ingreso = CLAVE.toCharArray()
        b.auth.autenticar("ana", ingreso)
        assertTrue(ingreso.all { it == '\u0000' })
    }
}
