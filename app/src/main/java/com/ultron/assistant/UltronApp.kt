package com.ultron.assistant

import android.app.Application
import java.io.File

/** Saves any crash to a file so it can be shown (and reported) on the next launch. */
class UltronApp : Application() {
    override fun onCreate() {
        super.onCreate()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                File(filesDir, "crash.txt").writeText(
                    "Ultron ${BuildConfig.VERSION_NAME} crash on ${t.name}:\n" + e.stackTraceToString().take(4000)
                )
            } catch (_: Throwable) {}
            previous?.uncaughtException(t, e)
        }
        UltronCore.init(this)
    }

    fun takeCrashReport(): String? {
        val f = File(filesDir, "crash.txt")
        if (!f.exists()) return null
        return f.readText().also { f.delete() }
    }
}
