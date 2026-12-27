package com.chumpautomation.forgepal.theforge.compiler

import android.app.Service
import android.content.Intent
import android.os.IBinder

/**
 * Isolated compiler service hosted in android:process=":compiler".
 * Full Messenger IPC and 5-stage pipeline wiring land in Tasks 7 and 8.
 */
class ApkCompilerService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null
}
