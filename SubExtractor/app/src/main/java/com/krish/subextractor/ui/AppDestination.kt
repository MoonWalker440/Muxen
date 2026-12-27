// SPDX-License-Identifier: GPL-2.0-or-later
// Copyright (C) 2026 AnantoArafin

package com.krish.subextractor.ui

/** The first five are bottom bar tabs; Settings and About open on top of them. */
enum class AppDestination(val label: String) {
    Home("Home"),
    Subtitles("Subs"),
    Lab("Mux"),
    Inspect("Inspect"),
    History("History"),
    Settings("Settings"),
    About("About"),
    ;

    val isTab: Boolean get() = ordinal <= History.ordinal
}
