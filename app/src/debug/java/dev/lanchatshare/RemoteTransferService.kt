package dev.lanchatshare

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import androidx.core.content.ContextCompat
import dev.lanchatshare.connectivity.RemoteTestLink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

internal object RemoteSession {
    private var link: RemoteTestLink? = null

    @Synchronized fun get(context: Context): RemoteTestLink =
        link ?: RemoteTestLink(context.applicationContext).also { link = it }

    fun open(context: Context): RemoteTestLink {
        ContextCompat.startForegroundService(
            context,
            Intent(context, RemoteTransferService::class.java)
        )
        return get(context)
    }

    @Synchronized fun close() {
        link?.close()
        link = null
    }
}

/** A user-started remote session owns the endpoint beyond the Compose screen lifecycle. */
class RemoteTransferService : Service() {
    companion object {
        private const val STOP = "dev.lanchatshare.STOP_REMOTE"
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var notificationJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        channels()
        startForeground(32, notification("Remote connection starting"))
        val session = RemoteSession.get(this)
        scope.launch { holdTransferPower(session.activeOperations) }
        notificationJob = scope.launch {
            combine(session.state, session.activeOperations) { state, active ->
                if (active > 0 && state.transferTotal > 0) {
                    "Remote file transfer · ${state.transferred * 100 / state.transferTotal}%"
                } else if (state.peer.isNotBlank()) {
                    "Connected · ${state.path}"
                } else {
                    state.status
                }
            }.distinctUntilChanged().collect { description ->
                getSystemService(
                    NotificationManager::class.java
                ).notify(32, notification(description))
            }
        }
    }

    private fun notification(description: String): Notification {
        val open = PendingIntent.getActivity(
            this,
            32,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stop = PendingIntent.getService(
            this,
            33,
            Intent(this, RemoteTransferService::class.java).setAction(STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return Notification.Builder(this, "local_chat")
            .setSmallIcon(R.drawable.nav_nearby)
            .setContentTitle("LanChatShare remote session")
            .setContentText(description)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Disconnect", stop).build())
            .setOngoing(true)
            .build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        notificationJob?.cancel()
        scope.cancel()
        RemoteSession.close()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
