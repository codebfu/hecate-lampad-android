// Copyright (C) 2026 Gaultier HUBERT
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.codebfu.hecate.lampad

import android.app.KeyguardManager
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.os.Bundle
import android.os.PowerManager
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONObject

/**
 * `android.screen.unlock` / `android.screen.lock`.
 *
 * Unlocking types the opt-in secret ([RemoteUnlockStore]) into the lock-screen
 * bouncer through the accessibility service, exactly like a person would.
 * Safety rules:
 * - the feature is off unless enabled on the device;
 * - exactly one attempt per command, never retried;
 * - a failed attempt disables the feature (the user must re-enable it), so a
 *   changed code can never trigger repeated wrong entries or lockouts;
 * - the lock type on screen must match the stored type, otherwise nothing is typed;
 * - the secret is never logged or returned.
 */
class KeyguardUnlocker(private val context: Context, private val store: RemoteUnlockStore) {
    companion object {
        private const val TAG = "HecateLampad"
        private const val SYSTEMUI = "com.android.systemui"
        private const val PASSWORD_ID = "$SYSTEMUI:id/passwordEntry"
        private const val PATTERN_ID = "$SYSTEMUI:id/lockPatternView"
        private const val ENTER_ID = "$SYSTEMUI:id/key_enter"
        private const val UNLOCK_WAIT_MS = 4_000L
        private const val BOUNCER_SWIPES = 3
    }

    private val keyguard = context.getSystemService(KeyguardManager::class.java)

    fun lock(): BridgeResult {
        if (Privileges.deviceOwner(context)) {
            context.getSystemService(DevicePolicyManager::class.java).lockNow()
            return jsonResult("ok" to true, "method" to "device_owner")
        }
        LampadAccessibilityService.require().global(KeyMapping.GLOBAL_LOCK_SCREEN)
        return jsonResult("ok" to true, "method" to "accessibility")
    }

    fun unlock(): BridgeResult {
        if (!keyguard.isKeyguardLocked) {
            return jsonResult("ok" to true, "already_unlocked" to true)
        }
        if (!store.isEnabled()) {
            throw BridgeException(
                "permission_denied",
                "remote unlock is disabled on this device (opt-in in the Hecate Lampad app)",
            )
        }
        val service = LampadAccessibilityService.require()
        wakeScreen()
        if (!keyguard.isDeviceSecure) {
            showBouncer(service, 0)
            return waitForUnlock("swipe")
        }

        val stored = store.load()
            ?: throw BridgeException("remote", "stored unlock code is unreadable; re-enable remote unlock on the device")
        try {
            // Only swipe when the bouncer is not already up. Swiping is not a
            // code attempt, so it may be repeated if the lock screen ignored it.
            var bouncer = findBouncer(service)
            var swipes = 0
            while (!bouncer.visible && swipes < BOUNCER_SWIPES) {
                showBouncer(service, swipes)
                swipes++
                bouncer = findBouncer(service)
            }
            when {
                bouncer.pattern -> throw BridgeException(
                    "display_unsupported",
                    "the device uses a pattern lock; remote unlock supports PIN and password only",
                )
                bouncer.password != null && stored.type != UnlockSecretType.PASSWORD ||
                    bouncer.pinKeys.isNotEmpty() && stored.type != UnlockSecretType.PIN -> throw BridgeException(
                    "remote",
                    "the lock type on screen does not match the stored code type; nothing was typed",
                )
                stored.type == UnlockSecretType.PIN && bouncer.pinKeys.size == 10 -> typePin(service, bouncer, stored.secret)
                stored.type == UnlockSecretType.PASSWORD && bouncer.password != null -> typePassword(bouncer.password, stored.secret)
                else -> throw BridgeException("no_active_gui_session", "lock screen input not found; nothing was typed")
            }
            return waitForUnlock(stored.type.name.lowercase())
        } catch (error: UnlockAttemptFailed) {
            // One attempt only: turn the feature off so nothing retries with a wrong code.
            store.disable()
            Log.w(TAG, "remote unlock attempt failed; remote unlock disabled on the device")
            throw BridgeException(
                "remote",
                "unlock failed (wrong or changed code?); remote unlock has been disabled on the device and must be re-enabled there",
            )
        } finally {
            stored.secret.fill('\u0000')
        }
    }

    private class UnlockAttemptFailed : Exception()

    private class Bouncer(
        val pinKeys: Map<Char, AccessibilityNodeInfo>,
        val enter: AccessibilityNodeInfo?,
        val password: AccessibilityNodeInfo?,
        val pattern: Boolean,
    ) {
        val visible: Boolean get() = pattern || password != null || pinKeys.size == 10
    }

    private fun wakeScreen() {
        val power = context.getSystemService(PowerManager::class.java)
        if (!power.isInteractive) {
            @Suppress("DEPRECATION")
            power.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                "hecate-lampad:unlock",
            ).acquire(5_000)
            // Leaving always-on display takes a moment before the lock screen
            // accepts gestures.
            Thread.sleep(1_200)
        }
    }

    /**
     * Swipe up on the lock screen to reveal the PIN/password bouncer. The
     * lane avoids the device-entry icon: on phones with an under-display
     * fingerprint sensor a swipe crossing it is taken as a sensor touch and the
     * bouncer never shows. Each retry uses the next lane.
     */
    private fun showBouncer(service: LampadAccessibilityService, attempt: Int) {
        val display = Screen(context).primary()
        val lanes = BouncerSwipe.lanes(display.width, deviceEntryIconSpan(service))
        val x = lanes[attempt % lanes.size]
        // A long, unhurried swipe: short or fast flicks are ignored by some
        // lock screens (Android 15 SystemUI on the emulator).
        service.stroke(listOf(x to display.height * 0.80f, x to display.height * 0.15f), 500)
        Thread.sleep(900)
    }

    /** Horizontal span of the fingerprint / lock icon on the lock screen, if any. */
    private fun deviceEntryIconSpan(service: LampadAccessibilityService): IntRange? {
        fun find(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
            val id = node.viewIdResourceName.orEmpty()
            if (node.isVisibleToUser && (id.contains("device_entry_icon") || id.contains("lock_icon"))) return node
            for (i in 0 until node.childCount) node.getChild(i)?.let { child -> find(child)?.let { return it } }
            return null
        }
        val icon = systemUiRoots(service).firstNotNullOfOrNull { find(it) } ?: return null
        val bounds = android.graphics.Rect().also { icon.getBoundsInScreen(it) }
        return if (bounds.width() > 0) bounds.left..bounds.right else null
    }

    private fun systemUiRoots(service: LampadAccessibilityService): List<AccessibilityNodeInfo> {
        val roots = service.interactiveWindows().mapNotNull { it.root }.toMutableList()
        service.activeRoot()?.let { roots += it }
        return roots.filter { it.packageName?.toString() == SYSTEMUI }
    }

    private fun findBouncer(service: LampadAccessibilityService): Bouncer {
        val pinKeys = mutableMapOf<Char, AccessibilityNodeInfo>()
        var enter: AccessibilityNodeInfo? = null
        var password: AccessibilityNodeInfo? = null
        var pattern = false
        fun visit(node: AccessibilityNodeInfo) {
            val id = node.viewIdResourceName
            when {
                id == PASSWORD_ID -> password = node
                id == PATTERN_ID -> pattern = true
                id == ENTER_ID -> enter = node
            }
            // PIN pad keys: match the digit shown (works with scrambled layouts).
            if (node.isVisibleToUser && node.isClickable) {
                val label = (node.contentDescription ?: node.text)?.toString()?.trim().orEmpty()
                val digit = label.singleOrNull() ?: childDigit(node)
                if (digit != null && digit in '0'..'9' && digit !in pinKeys) pinKeys[digit] = node
            }
            for (i in 0 until node.childCount) node.getChild(i)?.let { visit(it) }
        }
        systemUiRoots(service).forEach { visit(it) }
        return Bouncer(pinKeys, enter, password, pattern)
    }

    /** Digit text held by a child view (AOSP NumPadKey renders it in a TextView). */
    private fun childDigit(node: AccessibilityNodeInfo): Char? {
        for (i in 0 until node.childCount) {
            val text = node.getChild(i)?.text?.toString()?.trim() ?: continue
            if (text.length == 1 && text[0] in '0'..'9') return text[0]
        }
        return null
    }

    private fun typePin(service: LampadAccessibilityService, bouncer: Bouncer, secret: CharArray) {
        for (digit in secret) {
            val key = bouncer.pinKeys[digit] ?: throw BridgeException("remote", "PIN pad key not found; nothing more typed")
            if (!key.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                val bounds = android.graphics.Rect().also { key.getBoundsInScreen(it) }
                service.tap(bounds.exactCenterX(), bounds.exactCenterY())
            }
            Thread.sleep(90)
        }
        Thread.sleep(250)
        // PINs without auto-confirm need the enter key.
        if (keyguard.isKeyguardLocked) bouncer.enter?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    private fun typePassword(field: AccessibilityNodeInfo, secret: CharArray) {
        field.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, String(secret))
        }
        if (!field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
            throw BridgeException("remote", "lock screen password field rejected input; nothing submitted")
        }
        Thread.sleep(150)
        field.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
    }

    private fun waitForUnlock(method: String): BridgeResult {
        val deadline = System.currentTimeMillis() + UNLOCK_WAIT_MS
        while (System.currentTimeMillis() < deadline) {
            if (!keyguard.isKeyguardLocked) {
                return jsonResult("ok" to true, "unlocked" to true, "method" to method)
            }
            Thread.sleep(200)
        }
        throw UnlockAttemptFailed()
    }

    /** Extra fields for `android.status`. */
    fun putStatus(target: JSONObject): JSONObject = target
        .put("remote_unlock_enabled", store.isEnabled())
        .put("remote_unlock_type", store.storedType()?.name?.lowercase() ?: JSONObject.NULL)
}

/** Choice of the vertical swipe lane used to reveal the bouncer (pure, unit-tested). */
object BouncerSwipe {
    private val FRACTIONS = listOf(0.5f, 0.25f, 0.75f)

    /** X positions to swipe on, in order, skipping lanes near [avoid] (the device-entry icon). */
    fun lanes(width: Int, avoid: IntRange?): List<Float> {
        val margin = width * 0.1f
        val lanes = FRACTIONS.map { width * it }.filter { x ->
            avoid == null || x < avoid.first - margin || x > avoid.last + margin
        }
        return lanes.ifEmpty { listOf(width * 0.1f) }
    }
}
