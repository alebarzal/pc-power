package com.pcpower.app.power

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
import com.pcpower.app.R
import com.pcpower.app.data.OffAction
import com.pcpower.app.data.formatSeconds
import com.pcpower.app.ui.MainActivity

/**
 * Aviso al terminar un encendido o apagado (o al darlo por fallido). Siempre la
 * misma notificación: un "ha arrancado" tardío sustituye al "no se ha podido".
 */
object PowerNotifier {
    private const val CHANNEL = "power_done"
    private const val ID = 1001

    /** Lo que ha pasado, para el texto del aviso. */
    sealed interface Event {
        /** [tookMs]: lo que ha tardado desde el toque (null si no se cronometró). */
        data class Done(val on: Boolean, val tookMs: Long?) : Event
        data class Failed(val on: Boolean) : Event
    }

    /** Título y texto del aviso (aparte para poder probarlo). */
    fun texts(e: Event, name: String, off: OffAction, stillWatching: Boolean): Pair<String, String> = when (e) {
        is Event.Done -> {
            val what = if (e.on) "encendido" else when (off) {
                OffAction.SHUTDOWN -> "apagado"
                OffAction.SLEEP -> "suspendido"
                OffAction.HIBERNATE -> "hibernado"
            }
            val took = e.tookMs?.let { "Ha tardado ${formatSeconds((it + 500) / 1000)}" } ?: "Listo"
            "$name $what" to took
        }
        is Event.Failed -> {
            val verb = if (e.on) "encender" else off.label.lowercase()
            "No se ha podido $verb $name" to
                if (stillWatching) "Sigo atento: si lo consigue en los próximos minutos, te aviso." else "Abre la app para reintentar."
        }
    }

    fun notify(context: Context, e: Event, name: String, off: OffAction, stillWatching: Boolean) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) return
        ensureChannel(context)
        val (title, text) = texts(e, name, off, stillWatching)
        val open = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val color = if (e is Event.Failed) 0xFFE5484D.toInt() else if ((e as Event.Done).on) 0xFF19B35E.toInt() else 0xFFF09A0E.toInt()
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_power)
            .setContentTitle(title)
            .setContentText(text)
            .setColor(color)
            .setContentIntent(open)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(ID, n) }
    }

    private fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = context.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) != null) return
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Encendido y apagado", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Aviso cuando el PC termina de encenderse o apagarse"
            }
        )
    }
}
