package com.openmp.app

import android.app.Application
import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class App : Application() {
    companion object {
        lateinit var ctx: Context
            private set
    }

    override fun onCreate() {
        super.onCreate()
        ctx = applicationContext
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            var written = false
            for (dir in listOf(getExternalFilesDir(null), cacheDir, filesDir)) {
                if (dir == null) continue
                try {
                    val stack = Log.getStackTraceString(e)
                    File(dir, "crash.txt").appendText("==== crash ${now()} thread=${thread.name} ====\n$stack\nprev=$prev\n")
                    written = true
                    break
                } catch (ignored: Exception) {}
            }
            if (!written) {
                try { Log.e("omp", "CRASH (no file): ${thread.name}", e) } catch (ignored: Exception) {}
            }
        }
    }

    private fun now(): String = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())

    private fun isMainProcess(): Boolean {
        return try {
            val am = getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
            val myPid = android.os.Process.myPid()
            am.runningAppProcesses?.any { it.pid == myPid && it.processName == packageName } ?: true
        } catch (e: Exception) { true }
    }
}
