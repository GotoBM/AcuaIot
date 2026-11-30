package cl.inacap.acuaiot.datos

/** Un usuario guardado. Nunca contiene la contraseña: solo la sal y el resumen. */
class Usuario(
    val nombre: String,
    val sal: ByteArray,
    val hash: ByteArray,
    val rol: String,
    val iteraciones: Int,
)

/**
 * Dónde se guardan los usuarios. La app usa SQLite ([BaseDatos]); las pruebas usan una
 * versión en memoria, así la lógica de autenticación se prueba sin Android.
 */
interface RepositorioUsuarios {
    fun hayUsuarios(): Boolean
    fun buscar(nombre: String): Usuario?

    /** Devuelve false si ya existe un usuario con ese nombre. */
    fun insertar(usuario: Usuario): Boolean
}
