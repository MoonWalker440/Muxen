// SPDX-License-Identifier: GPL-2.0-or-later
// Copyright (C) 2026 AnantoArafin

package com.krish.subextractor.ui

/** [Home] to [Inspect] share the screen with the bottom bar; Settings and About open on top of it. */
enum class AppDestination(val label: String) {
    Home("Home"),
    Tools("Tools"),
    Tasks("Tasks"),
    Presets("Presets"),
    Subtitles("Subtitles"),
    Lab("Mux"),
    Inspect("Inspect"),
    Settings("Settings"),
    About("About"),
    ;

    val isTab: Boolean get() = ordinal <= Inspect.ordinal
    val inBar: Boolean get() = ordinal <= Presets.ordinal
}
