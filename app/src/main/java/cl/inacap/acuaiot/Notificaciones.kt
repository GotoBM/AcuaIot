package cl.inacap.acuaiot

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

/**
 * Notificaciones locales (NotificationCompat): la app las genera al recibir algo por el enlace,
 * sin servidor. Desde Android 8 van en un canal; desde Android 13 necesitan POST_NOTIFICATIONS
 * (se pide en MainActivity). Sin ese permiso, [mostrar] no hace nada y la app sigue funcionando.
 */
object Notificaciones {
    private const val CANAL_ALERTAS = "alertas"
    private const val CANAL_EVENTOS = "eventos"

    /**
     * Cada tipo de aviso usa un id fijo: un aviso nuevo del mismo tipo reemplaza al anterior
     * en vez de acumular decenas en la barra.
     */
    enum class Tipo(val id: Int, val alerta: Boolean) {
        NIVEL_CRITICO(1, alerta = true),
        ENLACE_PERDIDO(2, alerta = true),
        FAILSAFE(3, alerta = true),
        COMANDO_RECIBIDO(4, alerta = false),
        COMANDO_RECHAZADO(5, alerta = false),
    }

    /** Se llama una vez al abrir la app. Crear un canal que ya existe no hace nada. */
    fun crearCanales(contexto: Context) {
        val gestor = contexto.getSystemService(NotificationManager::class.java) ?: return
        gestor.createNotificationChannel(
            NotificationChannel(CANAL_ALERTAS, "Alertas del estanque", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Nivel crítico, enlace perdido y fail-safe del Nodo"
            },
        )
        gestor.createNotificationChannel(
            NotificationChannel(CANAL_EVENTOS, "Comandos", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Comandos recibidos por el Nodo y comandos rechazados"
            },
        )
    }

    fun tienePermiso(contexto: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(contexto, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED

    fun mostrar(contexto: Context, tipo: Tipo, titulo: String, texto: String) {
        if (!tienePermiso(contexto)) return

        // Tocar la notificación abre la app (FLAG_IMMUTABLE: nadie más puede modificar el Intent).
        val abrir = PendingIntent.getActivity(
            contexto, 0,
            Intent(contexto, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(contexto, if (tipo.alerta) CANAL_ALERTAS else CANAL_EVENTOS)
            .setSmallIcon(if (tipo.alerta) android.R.drawable.ic_dialog_alert else android.R.drawable.ic_dialog_info)
            .setContentTitle(titulo)
            .setContentText(texto)
            .setStyle(NotificationCompat.BigTextStyle().bigText(texto))
            .setPriority(if (tipo.alerta) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(if (tipo.alerta) NotificationCompat.CATEGORY_ALARM else NotificationCompat.CATEGORY_STATUS)
            .setContentIntent(abrir)
            .setAutoCancel(true)
            .build()
        try {
            NotificationManagerCompat.from(contexto).notify(tipo.id, n)
        } catch (e: SecurityException) {
            // El usuario quitó el permiso justo ahora: se ignora, la app sigue.
        }
    }
}
