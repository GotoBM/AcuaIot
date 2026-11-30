package cl.inacap.acuaiot.datos

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * SQLite local. Se guarda la sal y el resumen PBKDF2, nunca la contraseña.
 * Todas las consultas usan parámetros (?) en vez de pegar texto: eso impide la inyección SQL.
 * Las llamadas pueden tardar: se usan fuera del hilo de la interfaz (ver Sesion).
 *
 * Versión 1: usuarios. Versión 2 (Hito 6): lecturas del Nodo y eventos.
 */
class BaseDatos(contexto: Context) :
    SQLiteOpenHelper(contexto, "acuaiot.db", null, VERSION), RepositorioUsuarios, RepositorioHistorial {

    companion object {
        const val VERSION = 2
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE usuarios (" +
                "usuario TEXT PRIMARY KEY, " +
                "sal BLOB NOT NULL, " +
                "hash BLOB NOT NULL, " +
                "rol TEXT NOT NULL, " +
                "iteraciones INTEGER NOT NULL)",
        )
        crearTablasHistorial(db)
    }

    /** Migración: quien ya tenía la versión 1 conserva sus usuarios y recibe las tablas nuevas. */
    override fun onUpgrade(db: SQLiteDatabase, anterior: Int, nueva: Int) {
        if (anterior < 2) crearTablasHistorial(db)
    }

    private fun crearTablasHistorial(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS lecturas (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "momento INTEGER NOT NULL, " +
                "nivel INTEGER NOT NULL, " +
                "bomba INTEGER NOT NULL, " +
                "manual INTEGER NOT NULL, " +
                "uon INTEGER NOT NULL, " +
                "uoff INTEGER NOT NULL, " +
                "failsafe INTEGER NOT NULL)",
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS eventos (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "momento INTEGER NOT NULL, " +
                "origen TEXT NOT NULL, " +
                "tipo TEXT NOT NULL, " +
                "texto TEXT NOT NULL)",
        )
    }

    // ------------------------------------------------------------ usuarios

    override fun hayUsuarios(): Boolean =
        readableDatabase.rawQuery("SELECT 1 FROM usuarios LIMIT 1", null).use { it.moveToFirst() }

    override fun buscar(nombre: String): Usuario? =
        readableDatabase.rawQuery(
            "SELECT usuario, sal, hash, rol, iteraciones FROM usuarios WHERE usuario = ?",
            arrayOf(nombre),
        ).use { c ->
            if (c.moveToFirst()) {
                Usuario(c.getString(0), c.getBlob(1), c.getBlob(2), c.getString(3), c.getInt(4))
            } else {
                null
            }
        }

    override fun insertar(usuario: Usuario): Boolean {
        val fila = ContentValues().apply {
            put("usuario", usuario.nombre)
            put("sal", usuario.sal)
            put("hash", usuario.hash)
            put("rol", usuario.rol)
            put("iteraciones", usuario.iteraciones)
        }
        // insert() devuelve -1 si el nombre ya existe (clave primaria).
        return writableDatabase.insert("usuarios", null, fila) != -1L
    }

    // ------------------------------------------------------------ historial (Hito 6)

    override fun insertarLectura(l: Lectura) {
        val fila = ContentValues().apply {
            put("momento", l.momento)
            put("nivel", l.nivel)
            put("bomba", if (l.bomba) 1 else 0)
            put("manual", if (l.manual) 1 else 0)
            put("uon", l.uon)
            put("uoff", l.uoff)
            put("failsafe", if (l.failsafe) 1 else 0)
        }
        writableDatabase.insert("lecturas", null, fila)
    }

    override fun insertarEvento(e: Evento) {
        val fila = ContentValues().apply {
            put("momento", e.momento)
            put("origen", e.origen)
            put("tipo", e.tipo)
            put("texto", e.texto)
        }
        writableDatabase.insert("eventos", null, fila)
    }

    // Se ordena por id (orden de llegada): la hora del teléfono puede cambiar, el id no.
    override fun lecturas(limite: Int): List<Lectura> =
        readableDatabase.rawQuery(
            "SELECT momento, nivel, bomba, manual, uon, uoff, failsafe FROM lecturas ORDER BY id DESC LIMIT ?",
            arrayOf(limite.toString()),
        ).use { c ->
            buildList {
                while (c.moveToNext()) {
                    add(
                        Lectura(
                            c.getLong(0), c.getInt(1), c.getInt(2) == 1, c.getInt(3) == 1,
                            c.getInt(4), c.getInt(5), c.getInt(6) == 1,
                        ),
                    )
                }
            }
        }

    override fun eventos(limite: Int): List<Evento> =
        readableDatabase.rawQuery(
            "SELECT momento, origen, tipo, texto FROM eventos ORDER BY id DESC LIMIT ?",
            arrayOf(limite.toString()),
        ).use { c ->
            buildList { while (c.moveToNext()) add(Evento(c.getLong(0), c.getString(1), c.getString(2), c.getString(3))) }
        }

    override fun resumenLecturas(): ResumenLecturas =
        readableDatabase.rawQuery("SELECT COUNT(*), MIN(nivel), MAX(nivel), AVG(nivel) FROM lecturas", null).use { c ->
            c.moveToFirst()
            val total = c.getInt(0)
            if (total == 0) {
                ResumenLecturas(0, null, null, null)
            } else {
                ResumenLecturas(total, c.getInt(1), c.getInt(2), c.getDouble(3))
            }
        }

    override fun recortar(maxLecturas: Int, maxEventos: Int) {
        val db = writableDatabase
        db.execSQL(
            "DELETE FROM lecturas WHERE id <= (SELECT id FROM lecturas ORDER BY id DESC LIMIT 1 OFFSET ?)",
            arrayOf(maxLecturas),
        )
        db.execSQL(
            "DELETE FROM eventos WHERE id <= (SELECT id FROM eventos ORDER BY id DESC LIMIT 1 OFFSET ?)",
            arrayOf(maxEventos),
        )
    }
}
