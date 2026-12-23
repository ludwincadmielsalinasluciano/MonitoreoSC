package com.monitoreosc

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import com.monitoreosc.ui.MusicianRuntime

/** Mantiene vivo el sonido y el WiFi rápido aunque se bloquee la pantalla o se abra otra app. */
class ListeningService : Service() {
    private var releaseWifi: (() -> Unit)? = null
    private var awake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_LEAVE) {
            MusicianRuntime.session.disconnect()
            stopSelf()
            return START_NOT_STICKY
        }
        val notification = notification(intent?.getStringExtra(EXTRA_SERVER).orEmpty())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        if (releaseWifi == null) releaseWifi = WifiLowLatencyLock(this).acquire()
        if (awake == null) awake = keepProcessorAwake()
        // Primero se anuncia y después se mira `wanted`: así stop() nunca queda sin efecto.
        running = this
        if (!wanted) stopSelf()
        return START_NOT_STICKY
    }

    /** Con la pantalla apagada, el hilo que recibe el audio se dormiría sin esto. */
    private fun keepProcessorAwake(): PowerManager.WakeLock =
        getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MonitoreoSC:Escucha").apply {
            setReferenceCounted(false)
            acquire(MAX_AWAKE_MS)
        }

    override fun onDestroy() {
        if (running === this) running = null
        releaseWifi?.invoke()
        releaseWifi = null
        awake?.takeIf { it.isHeld }?.release()
        awake = null
        super.onDestroy()
    }

    /** Cerrar la app desde "recientes" es una forma clara de decir "ya terminé". */
    override fun onTaskRemoved(rootIntent: Intent?) {
        MusicianRuntime.session.disconnect()
        stopSelf()
    }

    private fun notification(server: String): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "Escuchando", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) },
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE,
        )
        val leave = PendingIntent.getService(
            this, 1, Intent(this, ListeningService::class.java).setAction(ACTION_LEAVE), PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_monitor)
            .setContentTitle("Escuchando tu mezcla")
            .setContentText(server)
            .setContentIntent(open)
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .addAction(Notification.Action.Builder(null, "Salir", leave).build())
            .build()
    }

    companion object {
        private const val CHANNEL = "escucha"
        private const val NOTIFICATION_ID = 1
        private const val EXTRA_SERVER = "servidor"
        private const val ACTION_LEAVE = "com.monitoreosc.SALIR"
        private const val MAX_AWAKE_MS = 12 * 60 * 60 * 1000L

        @Volatile private var running: ListeningService? = null
        @Volatile private var wanted = false

        fun start(context: Context, server: String) {
            wanted = true
            // Con la app en segundo plano Android puede negarlo; el sonido sigue mientras no la cierre.
            runCatching { context.startForegroundService(Intent(context, ListeningService::class.java).putExtra(EXTRA_SERVER, server)) }
                .onFailure { Log.w("MonitoreoSC", "No se pudo iniciar el servicio", it) }
        }

        /**
         * Detener un servicio que Android todavía está arrancando cierra la app con un error. Si aún
         * no llegó a onStartCommand, él mismo verá que ya no hace falta y se detendrá.
         */
        fun stop() {
            wanted = false
            running?.stopSelf()
        }
    }
}
