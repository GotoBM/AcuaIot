package cl.inacap.acuaiot.seguridad

/** Roles de la app. El operador puede enviar comandos; el observador solo monitorea (mínimo privilegio). */
object Roles {
    const val OPERADOR = "operador"
    const val OBSERVADOR = "observador"
}
