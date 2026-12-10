package com.simpletunnelssh.android.app

import android.content.Context
import android.os.Process
import java.io.File
import java.time.Instant
import kotlin.system.exitProcess

object AppCrashReporter {
    private const val MaxReportLength = 24_000

    @Volatile
    private var isInstalled = false

    fun install(context: Context) {
        if (isInstalled) {
            return
        }

        synchronized(this) {
            if (isInstalled) {
                return
            }

            val appContext = context.applicationContext
            val previousHandler = Thread.getDefaultUncaughtExceptionHandler()

            Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                writeReport(appContext, "Uncaught exception on thread '${thread.name}'", throwable)

                if (previousHandler != null) {
                    previousHandler.uncaughtException(thread, throwable)
                } else {
                    Process.killProcess(Process.myPid())
                    exitProcess(10)
                }
            }

            isInstalled = true
        }
    }

    fun recordHandled(context: Context, title: String, throwable: Throwable) {
        writeReport(context.applicationContext, title, throwable)
    }

    fun consumeLastReport(context: Context): String? {
        val reportFile = reportFile(context.applicationContext)
        if (!reportFile.exists()) {
            return null
        }

        return runCatching {
            reportFile.readText(Charsets.UTF_8)
        }.getOrNull()?.also {
            reportFile.delete()
        }
    }

    private fun writeReport(context: Context, title: String, throwable: Throwable) {
        runCatching {
            val reportFile = reportFile(context)
            reportFile.parentFile?.mkdirs()

            val content = buildString {
                appendLine(title)
                appendLine("Time: ${Instant.now()}")
                appendLine()
                append(throwable.stackTraceToString())
            }.take(MaxReportLength)

            reportFile.writeText(content, Charsets.UTF_8)
        }
    }

    private fun reportFile(context: Context): File {
        return File(AndroidStartupManager.getAppDirectory(context), "last-crash.txt")
    }
}