package com.vardan.dive

import android.app.Application
import android.content.Context
import android.os.Build
import java.io.File
import java.util.Date

class DiveApp : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
    }
}

/** Keeps the last crash in a private file so the app can show it on the next start. Never sent anywhere. */
object CrashLog {
    private fun file(c: Context) = File(c.filesDir, "last-crash.txt")

    fun install(c: Context) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            try {
                val version = c.packageManager.getPackageInfo(c.packageName, 0).versionName
                file(c).writeText(
                    "Dive $version, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), " +
                        "${Build.MANUFACTURER} ${Build.MODEL}\n${Date()}, thread ${thread.name}\n\n" +
                        e.stackTraceToString().take(12_000)
                )
            } catch (_: Throwable) {}
            previous?.uncaughtException(thread, e)
        }
    }

    fun read(c: Context): String? = try { file(c).takeIf { it.exists() }?.readText() } catch (_: Exception) { null }

    fun clear(c: Context) { file(c).delete() }
}
