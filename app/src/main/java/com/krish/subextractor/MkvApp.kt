// SPDX-License-Identifier: GPL-2.0-or-later
// Copyright (C) 2026 AnantoArafin

package com.krish.subextractor

import android.app.Application
import com.krish.subextractor.engine.ToolEngine
import com.krish.subextractor.job.JobManager
import com.krish.subextractor.log.CrashLogger

class MkvApp : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashLogger.install(this)
        ToolEngine.initialize(this)
        // Working copies left behind by a job that was killed.
        java.io.File(filesDir, "tools").deleteRecursively()
        JobManager.initialize(this)
        Updater.schedule(this)
    }
}
