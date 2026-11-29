package com.clipbots.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.*

/** The 24/7 runner: a foreground service that keeps pulling links off the queue. */
class BotService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loop: kotlinx.coroutines.Job? = null
    private var wake: PowerManager.WakeLock? = null

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        ServiceCompat.startForeground(this, 1, notif("Waiting for links"), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)

        if (wake == null) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "clipbots:run").apply { acquire() }
        }

        if (loop == null) {
            val store = Store(this)
            loop = scope.launch {
                BotLog.log("Bots started")
                while (isActive) {
                    val job = store.pop()
                    if (job == null) { delay(5_000); continue }
                    try {
                        notify("Working: ${job.url.takeLast(40)}")
                        Pipeline.run(applicationContext, store, job.url)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        BotLog.log("FAILED: ${e.message}")
                        if (job.tries < 2) {
                            BotLog.log("Retrying in 60s (attempt ${job.tries + 2} of 3)")
                            delay(60_000)
                            store.enqueue(job.url, job.tries + 1)
                        } else BotLog.log("Giving up on this link")
                    }
                    notify("Waiting for links")
                }
            }
            scope.launch {
                while (isActive) {
                    try {
                        Scheduler.tick(store)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        BotLog.log("Poster error: ${e.message}")
                    }
                    delay(60_000)
                }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        loop?.cancel()
        scope.cancel()
        wake?.let { if (it.isHeld) it.release() }
        BotLog.log("Bots stopped")
        super.onDestroy()
    }

    private fun notif(text: String): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("bots", "ClipBots", NotificationManager.IMPORTANCE_LOW))
        return Notification.Builder(this, "bots")
            .setContentTitle("ClipBots running")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setOngoing(true)
            .build()
    }

    private fun notify(text: String) {
        getSystemService(NotificationManager::class.java).notify(1, notif(text))
    }

    companion object {
        const val ACTION_STOP = "com.clipbots.app.STOP"
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED && Store(ctx).autostart) {
            ctx.startForegroundService(Intent(ctx, BotService::class.java))
        }
    }
}
