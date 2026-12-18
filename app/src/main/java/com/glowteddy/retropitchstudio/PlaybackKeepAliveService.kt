package com.glowteddy.retropitchstudio

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.media.MediaPlayer

class PlaybackKeepAliveService : Service() {
    companion object {
        // Retain the native player independently of MainActivity recreation.
        @Volatile var activePlayer: MediaPlayer? = null
        @Volatile var activePrepared: Boolean = false
        @Volatile var activeDuration: Int = 0
        @Volatile var activeIndex: Int = -1
        @Volatile var activeQueueSnapshot: List<TrackSnapshot> = emptyList()
    }

    data class TrackSnapshot(val uri: String, val title: String)

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= 26) {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(
                CHANNEL_ID, "Servicio de reproducción", NotificationManager.IMPORTANCE_MIN
            ))
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = createNotificationBuilder()
        val built = notification
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("Retro Pitch Studio")
            .setContentText("Reproducción de música activa")
            .setCategory(Notification.CATEGORY_SERVICE)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, built, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(NOTIFICATION_ID, built)
        }
        return START_NOT_STICKY
    }

    @Suppress("DEPRECATION")
    private fun createNotificationBuilder(): Notification.Builder =
        if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL_ID)
        else Notification.Builder(this)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        stopForeground(true)
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "retro_pitch_service"
        private const val NOTIFICATION_ID = 7307
    }
}
