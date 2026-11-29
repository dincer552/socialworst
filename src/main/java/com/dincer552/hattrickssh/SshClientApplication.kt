package com.dincer552.hattrickssh

import android.app.Application
import android.os.Build
import java.util.concurrent.atomic.AtomicBoolean

class SshClientApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        StoreUpdateTrace.record(
            this,
            "process",
            "started",
            "My App Store process created",
            extra = mapOf(
                "storeVersion" to BuildConfig.VERSION_NAME,
                "storeVersionCode" to BuildConfig.VERSION_CODE,
                "sdk" to Build.VERSION.SDK_INT,
                "device" to "${Build.MANUFACTURER} ${Build.MODEL}"
            )
        )
        installCrashLogger()
    }

    private fun installCrashLogger() {
        if (!crashLoggerInstalled.compareAndSet(false, true)) return
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                StoreUpdateTrace.exception(
                    applicationContext,
                    "uncaught_exception",
                    error,
                    mapOf("threadName" to thread.name, "threadId" to thread.id)
                )
            } catch (_: Exception) {
                // Never block Android's crash handler because diagnostics failed.
            }
            previous?.uncaughtException(thread, error)
        }
        StoreUpdateTrace.record(this, "diagnostics", "crash_handler_installed", "Uncaught exception logging enabled")
    }

    companion object {
        private val crashLoggerInstalled = AtomicBoolean(false)
    }
}
