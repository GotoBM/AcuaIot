package cl.inacap.acuaiot.seguridad

/** Lo que hace el enlace con cada línea: ponerla en el cable y sacarla de él. */
interface Canal {
    /** Lo que se escribe en el cable por cada línea enviada. */
    fun sellar(linea: String): String

    /** Lo que se entrega al receptor; null si la línea recibida no sirve. */
    fun abrir(sobre: String): String?

    /** Con qué termina cada línea en el cable. */
    val terminador: String get() = "\n"
}

/**
 * Sin cifrado: la línea viaja tal cual, como en las placas de EVA1.
 * Termina en \r\n porque los .ino usan println().
 */
object CanalPlano : Canal {
    override fun sellar(linea: String): String = linea
    override fun abrir(sobre: String): String? = sobre
    override val terminador: String = "\r\n"
}
