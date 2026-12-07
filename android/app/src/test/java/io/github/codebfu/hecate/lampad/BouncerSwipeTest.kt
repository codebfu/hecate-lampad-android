// Copyright (C) 2026 Gaultier HUBERT
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.codebfu.hecate.lampad

import org.junit.Assert.assertEquals
import org.junit.Test

class BouncerSwipeTest {
    @Test
    fun centerLaneFirstWithoutIcon() {
        assertEquals(listOf(540f, 270f, 810f), BouncerSwipe.lanes(1080, null))
    }

    @Test
    fun skipsCenterLaneOverUnderDisplayFingerprintSensor() {
        // Pixel 8a (GrapheneOS): device_entry_icon_fg spans x 438..642.
        assertEquals(listOf(270f, 810f), BouncerSwipe.lanes(1080, 438..642))
    }

    @Test
    fun skipsLanesCloseToTheIcon() {
        // Within 10 % of the width of the icon edge counts as crossing it.
        assertEquals(listOf(540f, 810f), BouncerSwipe.lanes(1080, 200..300))
    }

    @Test
    fun fallsBackToTheEdgeWhenEveryLaneIsCovered() {
        assertEquals(listOf(108f), BouncerSwipe.lanes(1080, 200..900))
    }
}
