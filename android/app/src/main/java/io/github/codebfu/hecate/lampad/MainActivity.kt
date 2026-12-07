// Copyright (C) 2026 Gaultier HUBERT
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.codebfu.hecate.lampad

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.google.zxing.integration.android.IntentIntegrator
import org.json.JSONObject
import rikka.shizuku.Shizuku
import java.util.concurrent.Executors

/** Enrollment (manual or QR), agent control and permission checklist. */
class MainActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private lateinit var paths: AgentPaths

    private lateinit var statusText: TextView
    private lateinit var serverInput: EditText
    private lateinit var tokenInput: EditText
    private lateinit var tagsInput: EditText
    private lateinit var permissions: LinearLayout
    private lateinit var remoteUnlockText: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        paths = AgentPaths(this)
        NativeAgent.init(this)
        setContentView(buildLayout())
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onDestroy() {
        worker.shutdown()
        super.onDestroy()
    }

    // ---- layout -------------------------------------------------------------

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun heading(text: String) = TextView(this).apply {
        this.text = text
        textSize = 18f
        setTypeface(typeface, Typeface.BOLD)
        setPadding(0, dp(20), 0, dp(6))
    }

    private fun button(text: String, onClick: () -> Unit) = Button(this).apply {
        this.text = text
        isAllCaps = false
        setOnClickListener { onClick() }
    }

    private fun row(vararg views: View) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        for (view in views) {
            addView(view, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
    }

    private fun buildLayout(): View {
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(32))
            // Take initial focus so the ScrollView does not jump to the first EditText.
            isFocusableInTouchMode = true
            descendantFocusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS
        }
        column.addView(TextView(this).apply {
            text = getString(R.string.app_name) + " " + NativeAgent.version()
            textSize = 22f
            setTypeface(typeface, Typeface.BOLD)
        })
        statusText = TextView(this).apply {
            setPadding(0, dp(8), 0, 0)
            setTextIsSelectable(true)
        }
        column.addView(statusText)

        column.addView(heading("Enrollment"))
        serverInput = EditText(this).apply {
            hint = "https://hecate.example:18443"
            inputType = InputType.TYPE_TEXT_VARIATION_URI
            setText(LampadPrefs.serverUrl(this@MainActivity))
        }
        tokenInput = EditText(this).apply {
            hint = "Enrollment token"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        tagsInput = EditText(this).apply { hint = "Custom tags (env:prod,site:paris)" }
        column.addView(serverInput)
        column.addView(tokenInput)
        column.addView(tagsInput)
        column.addView(row(button("Scan QR code") { scanQr() }, button("Enroll") { confirmEnroll() }))

        column.addView(heading("Agent"))
        column.addView(
            row(
                button("Start") {
                    LampadPrefs.setAgentEnabled(this, true)
                    AgentService.start(this)
                    refreshLater()
                },
                button("Stop") {
                    LampadPrefs.setAgentEnabled(this, false)
                    AgentService.stop(this)
                    refreshLater()
                },
                button("Forget") { confirmForget() },
            ),
        )
        column.addView(Switch(this).apply {
            text = "Keep CPU awake for instant commands (uses more battery)"
            isChecked = LampadPrefs.keepAwake(this@MainActivity)
            setOnCheckedChangeListener { _, checked ->
                LampadPrefs.setKeepAwake(this@MainActivity, checked)
                if (NativeAgent.isRunning()) AgentService.start(this@MainActivity)
            }
        })

        column.addView(heading(getString(R.string.remote_unlock_title)))
        remoteUnlockText = TextView(this)
        column.addView(remoteUnlockText)
        column.addView(button(getString(R.string.remote_unlock_open)) {
            startActivity(Intent(this, RemoteUnlockActivity::class.java))
        })

        column.addView(heading("Permissions and privileges"))
        permissions = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        column.addView(permissions)
        column.addView(button("Refresh") { refresh() })

        return ScrollView(this).apply {
            addView(column)
            // targetSdk ≥ 35 draws edge-to-edge: keep content clear of the system bars.
            setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(android.view.WindowInsets.Type.systemBars())
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
        }
    }

    private fun permissionRow(label: String, ok: Boolean, detail: String, action: String?, onClick: (() -> Unit)?) {
        val text = TextView(this).apply {
            this.text = (if (ok) "✅ " else "⚠️ ") + label + if (detail.isNotEmpty()) "\n$detail" else ""
            setPadding(0, dp(6), dp(8), dp(6))
        }
        val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        line.addView(text, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 2f))
        if (action != null && onClick != null) {
            line.addView(button(action, onClick), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        permissions.addView(line)
    }

    // ---- state --------------------------------------------------------------

    private fun refreshLater() = main.postDelayed({ refresh() }, 800)

    private fun refresh() {
        val unlockType = RemoteUnlockStore(this).storedType()
        remoteUnlockText.text = if (unlockType == null) {
            getString(R.string.remote_unlock_state_off)
        } else {
            getString(
                R.string.remote_unlock_state_on,
                getString(if (unlockType == UnlockSecretType.PIN) R.string.remote_unlock_type_pin else R.string.remote_unlock_type_password),
            )
        }
        renderPermissions(rootChecked = null)
        worker.execute {
            val root = Privileges.root()
            val summary = try {
                summarize(NativeAgent.status(paths))
            } catch (error: Exception) {
                "Status unavailable: ${error.message}"
            }
            main.post {
                if (!isDestroyed) {
                    statusText.text = summary
                    renderPermissions(rootChecked = root)
                }
            }
        }
    }

    private fun summarize(report: JSONObject): String {
        val local = report.optJSONObject("local") ?: JSONObject()
        val server = report.optJSONObject("server") ?: JSONObject()
        val service = report.optJSONObject("service") ?: JSONObject()
        val agentId = local.optString("agent_id").takeIf { it.isNotEmpty() && it != "null" }
        return buildString {
            appendLine("Device: ${NativeAgent.deviceName(this@MainActivity)}")
            appendLine("Enrollment: ${agentId ?: "not enrolled"}")
            local.optString("agent_state").takeIf { it.isNotEmpty() && it != "null" }?.let { appendLine("State: $it") }
            server.optString("url").takeIf { it.isNotEmpty() && it != "null" }?.let {
                appendLine("Server: $it (${if (server.optBoolean("reachable")) "reachable" else "unreachable"})")
            }
            append("Agent service: ${service.optString("status", "unknown")}")
        }
    }

    private fun renderPermissions(rootChecked: Boolean?) {
        permissions.removeAllViews()
        // Runtime notification permission only exists from Android 13.
        val notifications = android.os.Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        permissionRow("Notifications", notifications, "Required for the foreground service notification.",
            "Allow".takeIf { !notifications }) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
        }

        val accessibility = LampadAccessibilityService.connected()
        permissionRow("Accessibility service", accessibility,
            "Screen capture, taps, swipes, text input and UI tree (desktop.* / android.ui.*).",
            "Open settings".takeIf { !accessibility }) {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        val power = getSystemService(PowerManager::class.java)
        val battery = power.isIgnoringBatteryOptimizations(packageName)
        permissionRow("Unrestricted battery", battery, "Keeps the pull loop alive in the background.",
            "Allow".takeIf { !battery }) {
            @Suppress("BatteryLife")
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        }

        val installs = packageManager.canRequestPackageInstalls()
        permissionRow("Install apps", installs, "Needed for agent.update and android.app.install.",
            "Allow".takeIf { !installs }) {
            startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
        }

        val files = Environment.isExternalStorageManager()
        permissionRow("All files access", files, "Lets file.* commands reach shared storage (/sdcard).",
            "Allow".takeIf { !files }) {
            startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
        }

        val shizuku = Privileges.shizuku()
        val shizukuPending = Privileges.shizukuNeedsPermission()
        permissionRow("Shizuku (optional)", shizuku,
            when {
                shizuku -> "Granted: key events, app stop, silent installs, reboot, elevated shell."
                shizukuPending -> "Shizuku is running: grant access to Hecate Lampad."
                else -> "Not running. Install Shizuku and start it to unlock shell-level features."
            },
            "Grant".takeIf { shizukuPending }) {
            Shizuku.requestPermission(1)
        }

        val rootDetail = when (rootChecked) {
            null -> "Checking…"
            true -> "su available at ${Privileges.suPath()}."
            false -> if (Privileges.suBinary() != null) "su found but access was denied." else "No su binary found."
        }
        permissionRow("Root (optional)", rootChecked == true, rootDetail, "Re-check") {
            worker.execute {
                Privileges.recheckRoot()
                NativeAgent.invalidateCapabilities()
                main.post { refresh() }
            }
        }

        val owner = Privileges.deviceOwner(this)
        permissionRow("Device owner (optional)", owner,
            if (owner) "Silent installs/uninstalls and reboot are enabled."
            else "Provision on a fresh device: adb shell dpm set-device-owner $packageName/.LampadDeviceAdminReceiver",
            null, null)
    }

    // ---- enrollment ---------------------------------------------------------

    private fun handleIntent(intent: Intent?) {
        val data = intent?.dataString ?: return
        val link = EnrollmentLink.parse(data)
        if (link == null) {
            Toast.makeText(this, "Invalid enrollment link", Toast.LENGTH_LONG).show()
            return
        }
        applyLink(link)
    }

    private fun applyLink(link: EnrollmentLink) {
        serverInput.setText(link.serverUrl)
        tokenInput.setText(link.token)
        if (link.tags.isNotEmpty()) tagsInput.setText(link.tags)
        confirmEnroll()
    }

    private fun scanQr() {
        IntentIntegrator(this)
            .setDesiredBarcodeFormats(IntentIntegrator.QR_CODE)
            .setPrompt("Scan the enrollment QR code from Hecate → Machines → Enrollment")
            .setBeepEnabled(false)
            .setOrientationLocked(false)
            .initiateScan()
    }

    @Deprecated("Activity result API from the platform Activity")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        val result = IntentIntegrator.parseActivityResult(requestCode, resultCode, data)
        if (result == null) {
            @Suppress("DEPRECATION")
            super.onActivityResult(requestCode, resultCode, data)
            return
        }
        val contents = result.contents ?: return
        val link = EnrollmentLink.parse(contents)
        if (link == null) {
            Toast.makeText(this, "Not a Hecate enrollment QR code", Toast.LENGTH_LONG).show()
        } else {
            applyLink(link)
        }
    }

    private fun confirmEnroll() {
        val server = serverInput.text.toString().trim()
        val token = tokenInput.text.toString().trim()
        if (server.isEmpty() || token.isEmpty()) {
            Toast.makeText(this, "Server URL and token are required", Toast.LENGTH_LONG).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Enroll this device?")
            .setMessage("Hecate at $server will be able to run approved commands on this device.")
            .setPositiveButton("Enroll") { _, _ -> enroll(server, token, tagsInput.text.toString().trim()) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun enroll(server: String, token: String, tags: String) {
        statusText.text = "Enrolling…"
        worker.execute {
            // Stop the pull loop while the key/config are replaced.
            val wasRunning = NativeAgent.isRunning()
            if (wasRunning) NativeAgent.stop()
            val message = try {
                val result = NativeAgent.enroll(paths, server, token, tags)
                LampadPrefs.setServerUrl(this, server.trimEnd('/'))
                LampadPrefs.setAgentEnabled(this, true)
                main.post { AgentService.start(this) }
                "Enrolled as ${result.optString("agent_id")} (${result.optString("state")})"
            } catch (error: Exception) {
                // Keep the previous enrollment serving if it was running.
                if (wasRunning) main.post { AgentService.start(this) }
                "Enrollment failed: ${error.message}"
            }
            main.post {
                tokenInput.setText("")
                Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                refreshLater()
            }
        }
    }

    private fun confirmForget() {
        AlertDialog.Builder(this)
            .setTitle("Forget enrollment?")
            .setMessage("Deletes the local agent key and config. Revoke the machine in Hecate as well.")
            .setPositiveButton("Forget") { _, _ ->
                worker.execute {
                    val message = try {
                        NativeAgent.forget(paths)
                        LampadPrefs.setAgentEnabled(this, false)
                        main.post { AgentService.stop(this) }
                        "Enrollment removed"
                    } catch (error: Exception) {
                        "Forget failed: ${error.message}"
                    }
                    main.post {
                        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                        refreshLater()
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }
}
