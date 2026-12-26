package com.example.core.voice

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.ForgePalApp
import com.example.MainActivity
import com.example.R

/**
 * Foreground service backing hands-free microphone capture on Android 14/15+.
 * Never calls startForeground(microphone) unless RECORD_AUDIO is already granted.
 */
class VoiceSessionService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopVoiceAndSelf()
            return START_NOT_STICKY
        }

        if (!hasRecordAudioPermission(this)) {
            stopSelf()
            return START_NOT_STICKY
        }

        createNotificationChannel(this)
        val notification = buildNotification()

        val started = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            true
        } catch (_: SecurityException) {
            false
        } catch (_: IllegalStateException) {
            false
        }

        if (!started) {
            runCatching {
                (application as? ForgePalApp)?.container?.voiceSessionManager?.stopSession(
                    stopForegroundService = false,
                )
            }
            stopSelf()
            return START_NOT_STICKY
        }

        return START_NOT_STICKY
    }

    override fun onDestroy() {
        runCatching {
            (application as? ForgePalApp)?.container?.voiceSessionManager?.stopSession(
                stopForegroundService = false,
            )
        }
        super.onDestroy()
    }

    private fun stopVoiceAndSelf() {
        runCatching {
            (application as? ForgePalApp)?.container?.voiceSessionManager?.stopSession(
                stopForegroundService = false,
            )
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun buildNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            10,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val stopIntent = Intent(this, VoiceSessionService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this,
            11,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("ForgePal Hands-Free Voice")
            .setContentText("Microphone listening with on-device VAD.")
            .setOngoing(true)
            .setContentIntent(openPending)
            .addAction(0, "Stop", stopPending)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    companion object {
        const val ACTION_START = "com.example.action.VOICE_SESSION_START"
        const val ACTION_STOP = "com.example.action.VOICE_SESSION_STOP"
        const val CHANNEL_ID = "voice_session"
        private const val NOTIFICATION_ID = 4402

        fun hasRecordAudioPermission(context: Context): Boolean =
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO,
            ) == PackageManager.PERMISSION_GRANTED

        fun createNotificationChannel(context: Context) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                ?: return
            if (manager.getNotificationChannel(CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    context.getString(R.string.notification_channel_voice),
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = context.getString(R.string.notification_channel_voice_desc)
                    setShowBadge(false)
                }
                manager.createNotificationChannel(channel)
            }
        }

        fun startService(context: Context): Boolean {
            if (!hasRecordAudioPermission(context)) return false
            val intent = Intent(context, VoiceSessionService::class.java).apply {
                action = ACTION_START
            }
            return runCatching {
                ContextCompat.startForegroundService(context, intent)
                true
            }.getOrDefault(false)
        }

        fun stopService(context: Context) {
            runCatching {
                context.stopService(Intent(context, VoiceSessionService::class.java))
            }
        }
    }
}
