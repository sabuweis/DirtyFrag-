package com.sukisu.nova.ui

import androidx.compose.runtime.staticCompositionLocalOf

enum class UiMode(val value: String) {
    Miuix("miuix"),
    Material("material");

    companion object {
        /**
         * This build ships the Material tree only. The Miuix screens are still
         * in the source (they compile and the toggle is still readable) but no
         * stored preference can select them, so the UI a user sees is always
         * the SukiSU Material one.
         */
        fun fromValue(value: String): UiMode = Material

        val DEFAULT_VALUE = Material.value
    }
}

val LocalUiMode = staticCompositionLocalOf { UiMode.Material }
