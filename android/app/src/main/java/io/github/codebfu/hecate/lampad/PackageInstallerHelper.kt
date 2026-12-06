// Copyright (C) 2026 Gaultier HUBERT
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.codebfu.hecate.lampad

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.util.Log
import org.json.JSONObject
import java.io.File

/**
 * APK install/uninstall with the quietest method available:
 * device owner or installer-of-record sessions → root/Shizuku `pm` → user prompt.
 */
class PackageInstallerHelper(private val context: Context) {
    companion object {
        private const val TAG = "HecateLampad"
        const val EXTRA_OPERATION = "io.github.codebfu.hecate.lampad.OPERATION"
    }

    /** Android ≥ 12 lets the installer of record update its own app without a prompt. */
    private fun selfInstallerOfRecord(): Boolean = try {
        context.packageManager.getInstallSourceInfo(context.packageName).installingPackageName == context.packageName
    } catch (_: Exception) {
        false
    }

    fun install(file: File, selfUpdate: Boolean): JSONObject {
        val deviceOwner = Privileges.deviceOwner(context)
        val silentSession = deviceOwner || (selfUpdate && selfInstallerOfRecord())
        if (!silentSession && PrivilegedShell.available()) {
            val result = PrivilegedShell.exec(
                listOf("pm", "install", "-r", "-S", file.length().toString()),
                timeoutSecs = 600,
                stdin = file.inputStream(),
            ).requireSuccess("pm install")
            return JSONObject()
                .put("status", "installed")
                .put("method", "pm")
                .put("output", result.stdoutText.trim())
        }
        val sessionId = commitSession(file, selfUpdate)
        return JSONObject()
            .put("status", if (silentSession) "committed" else "pending_user_action")
            .put("method", "session")
            .put("session_id", sessionId)
    }

    private fun commitSession(file: File, selfUpdate: Boolean): Int {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            if (selfUpdate) setAppPackageName(context.packageName)
            if (android.os.Build.VERSION.SDK_INT >= 31) {
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
        }
        val sessionId = installer.createSession(params)
        installer.openSession(sessionId).use { session ->
            file.inputStream().use { input ->
                session.openWrite("base.apk", 0, file.length()).use { output ->
                    input.copyTo(output)
                    session.fsync(output)
                }
            }
            session.commit(statusReceiver(sessionId, if (selfUpdate) "self_update" else "install").intentSender)
        }
        Log.i(TAG, "committed install session $sessionId for ${file.name} (self_update=$selfUpdate)")
        return sessionId
    }

    fun uninstall(packageName: String): JSONObject {
        if (!Privileges.deviceOwner(context) && PrivilegedShell.available()) {
            val result = PrivilegedShell.exec(listOf("pm", "uninstall", packageName), 120)
                .requireSuccess("pm uninstall")
            return JSONObject().put("status", "uninstalled").put("method", "pm").put("output", result.stdoutText.trim())
        }
        val requestCode = packageName.hashCode()
        context.packageManager.packageInstaller.uninstall(packageName, statusReceiver(requestCode, "uninstall").intentSender)
        return JSONObject()
            .put("status", if (Privileges.deviceOwner(context)) "committed" else "pending_user_action")
            .put("method", "session")
            .put("package", packageName)
    }

    private fun statusReceiver(requestCode: Int, operation: String): PendingIntent {
        val intent = Intent(context, PackageInstallReceiver::class.java).putExtra(EXTRA_OPERATION, operation)
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
        )
    }
}

/** Receives PackageInstaller session results; surfaces confirmation prompts. */
class PackageInstallReceiver : BroadcastReceiver() {
    companion object {
        private const val TAG = "HecateLampad"
        private const val CHANNEL = "package-installs"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val operation = intent.getStringExtra(PackageInstallerHelper.EXTRA_OPERATION) ?: "install"
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = if (android.os.Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                } ?: return
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                try {
                    context.startActivity(confirm)
                } catch (error: Exception) {
                    Log.w(TAG, "cannot open $operation confirmation directly: ${error.message}")
                }
                notifyConfirmation(context, confirm)
            }
            PackageInstaller.STATUS_SUCCESS -> Log.i(TAG, "$operation succeeded")
            else -> Log.w(
                TAG,
                "$operation failed: status=$status ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}",
            )
        }
    }

    private fun notifyConfirmation(context: Context, confirm: Intent) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL,
                context.getString(R.string.notification_install_channel),
                NotificationManager.IMPORTANCE_HIGH,
            ),
        )
        val pending = PendingIntent.getActivity(
            context, 0, confirm, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_lampad)
            .setContentTitle(context.getString(R.string.notification_install_title))
            .setContentText(context.getString(R.string.notification_install_text))
            .setContentIntent(pending)
            .setAutoCancel(true)
            .build()
        manager.notify(confirm.hashCode(), notification)
    }
}
