// Copyright (C) 2026 Gaultier HUBERT
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.codebfu.hecate.lampad

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.admin.DeviceAdminReceiver
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import android.util.Log

/** Foreground service hosting the native pull loop. */
class AgentService : Service() {
    companion object {
        private const val TAG = "HecateLampad"
        private const val CHANNEL = "agent"
        private const val NOTIFICATION_ID = 1
        const val ACTION_STOP = "io.github.codebfu.hecate.lampad.STOP"

        fun start(context: Context) {
            context.startForegroundService(Intent(context, AgentService::class.java))
        }

        fun stop(context: Context) {
            context.startService(Intent(context, AgentService::class.java).setAction(ACTION_STOP))
        }
    }

    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            NativeAgent.stop()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        val paths = AgentPaths(this)
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification(paths), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            // Android 11–13 do not know the specialUse type declared in the manifest.
            startForeground(NOTIFICATION_ID, notification(paths))
        }
        NativeAgent.init(this)
        if (NativeAgent.start(paths)) Log.i(TAG, "agent service started")
        updateWakeLock()
        return START_STICKY
    }

    override fun onDestroy() {
        wakeLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
        super.onDestroy()
    }

    /** Optional partial wake lock so the pull loop keeps running in Doze. */
    private fun updateWakeLock() {
        val keepAwake = LampadPrefs.keepAwake(this)
        if (keepAwake && wakeLock == null) {
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "hecate-lampad:agent")
                .apply { acquire() }
        } else if (!keepAwake) {
            wakeLock?.takeIf { it.isHeld }?.release()
            wakeLock = null
        }
    }

    private fun notification(paths: AgentPaths): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.notification_channel), NotificationManager.IMPORTANCE_LOW),
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val server = LampadPrefs.serverUrl(this)
        val text = if (paths.enrolled() && server.isNotEmpty()) {
            getString(R.string.notification_running, server)
        } else {
            getString(R.string.notification_waiting)
        }
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_lampad)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }
}

/** Restarts the agent after boot and after self-updates. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        if (AgentPaths(context).enrolled() && LampadPrefs.agentEnabled(context)) {
            AgentService.start(context)
        }
    }
}

/** Device admin component; required to be provisioned as device owner. */
class LampadDeviceAdminReceiver : DeviceAdminReceiver()

/** Small persisted UI/agent settings. */
object LampadPrefs {
    private fun prefs(context: Context) = context.getSharedPreferences("lampad", Context.MODE_PRIVATE)

    fun keepAwake(context: Context) = prefs(context).getBoolean("keep_awake", false)
    fun setKeepAwake(context: Context, value: Boolean) = prefs(context).edit().putBoolean("keep_awake", value).apply()

    fun agentEnabled(context: Context) = prefs(context).getBoolean("agent_enabled", true)
    fun setAgentEnabled(context: Context, value: Boolean) = prefs(context).edit().putBoolean("agent_enabled", value).apply()

    fun serverUrl(context: Context): String = prefs(context).getString("server_url", "") ?: ""
    fun setServerUrl(context: Context, value: String) = prefs(context).edit().putString("server_url", value).apply()
}
