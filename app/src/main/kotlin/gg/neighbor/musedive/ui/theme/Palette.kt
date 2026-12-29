// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * The instrument look (MuseDive for iPhone's docs/DESIGN.md), tinted to the MuseDive logo family
 * (cyan/blue/purple on white, navy ink): a pale blue body, lighter modules and keys, one navy
 * display, and colour only for signals and the main action.
 */
@Immutable
data class Palette(
    val paper: Color,
    val surface: Color,
    val key: Color,
    val ink: Color,
    val ink2: Color,
    val hairline: Color,
    val dark: Boolean,
) {
    companion object {
        val Light = Palette(
            paper = Color(0xFFE6EEF7),
            surface = Color(0xFFF2F7FC),
            key = Color(0xFFFFFFFF),
            ink = Color(0xFF0A1F44),
            // 6.4:1 on paper, 6.9:1 on surface.
            ink2 = Color(0xFF42557A),
            hairline = Color(0xFFC3D3E8),
            dark = false,
        )
        val Dark = Palette(
            paper = Color(0xFF0A1428),
            surface = Color(0xFF101E38),
            key = Color(0xFF16294A),
            ink = Color(0xFFEEF4FF),
            // 9.5:1 on paper, 8.6:1 on surface.
            ink2 = Color(0xFFA9BCD9),
            hairline = Color(0xFF24365A),
            dark = true,
        )
    }
}

/** Colours that stay the same in light and dark. Filled keys carry black text on these. */
object Signal {
    /** The logo blue; black text on it is 5.8:1. */
    val hero = Color(0xFF1287F5)
    val stop = Color(0xFFF03A2E)
    /** A lamp that is off: its rim. */
    val socket = Color(0xFF757575)
    /** Switches that are on. */
    val on = Color(0xFF21854D)
    /** A step that is done. */
    val done = Color(0xFF31C66B)
    /** The display panel: deep logo navy instead of black. */
    val night = Color(0xFF071633)
}

/** 8 dp grid: 24 outside, 16 inside a module. */
object Space {
    val xs = 4.dp
    val s = 8.dp
    val m = 12.dp
    val l = 16.dp
    val xl = 24.dp
    val xxl = 32.dp
    val side = 24.dp
}

object Radius {
    val key = 10.dp
    val module = 14.dp
    val display = 22.dp
}

val LocalPalette = staticCompositionLocalOf { Palette.Light }
