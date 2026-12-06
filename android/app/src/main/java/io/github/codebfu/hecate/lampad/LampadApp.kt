// Copyright (C) 2026 Gaultier HUBERT
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.codebfu.hecate.lampad

import android.app.Application
import rikka.shizuku.Shizuku

class LampadApp : Application() {
    private val shizukuChanged = Shizuku.OnBinderReceivedListener { NativeAgent.invalidateCapabilities() }
    private val shizukuDead = Shizuku.OnBinderDeadListener { NativeAgent.invalidateCapabilities() }
    private val shizukuPermission = Shizuku.OnRequestPermissionResultListener { _, _ ->
        NativeAgent.invalidateCapabilities()
    }

    override fun onCreate() {
        super.onCreate()
        NativeAgent.init(this)
        Shizuku.addBinderReceivedListenerSticky(shizukuChanged)
        Shizuku.addBinderDeadListener(shizukuDead)
        Shizuku.addRequestPermissionResultListener(shizukuPermission)
    }
}
