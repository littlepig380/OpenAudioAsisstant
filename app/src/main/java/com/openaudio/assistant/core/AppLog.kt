package com.openaudio.assistant.core

import android.content.Context
import android.util.Log as AndroidLog
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** App-owned logs, independent of the small system logcat buffer. */
object AppLog {
    private const val SEGMENT_BYTES = 10L * 1024 * 1024
    private val writer = ThreadPoolExecutor(1, 1, 0L, TimeUnit.SECONDS,
        ArrayBlockingQueue(1024), { task -> Thread(task, "app-log").apply { isDaemon = true } },
        ThreadPoolExecutor.DiscardPolicy())
    @Volatile private var file: RollingLogFile? = null

    fun init(context: Context) {
        file = RollingLogFile(File(context.noBackupFilesDir, "logs"), SEGMENT_BYTES)
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                write("F", "Crash", "Uncaught exception on ${thread.name}", error, true)
            } finally {
                previous?.uncaughtException(thread, error)
            }
        }
        i("AppLog", "日志已启动，最多保留 30 MiB")
    }

    fun d(tag: String, message: String): Int { val r = AndroidLog.d(tag, message); write("D", tag, message); return r }
    fun i(tag: String, message: String): Int { val r = AndroidLog.i(tag, message); write("I", tag, message); return r }
    fun w(tag: String, message: String): Int { val r = AndroidLog.w(tag, message); write("W", tag, message); return r }
    fun e(tag: String, message: String): Int { val r = AndroidLog.e(tag, message); write("E", tag, message, sync = true); return r }
    fun e(tag: String, message: String, error: Throwable): Int {
        val r = AndroidLog.e(tag, message, error)
        write("E", tag, message, error, true)
        return r
    }

    private fun write(level: String, tag: String, message: String, error: Throwable? = null, sync: Boolean = false) {
        val target = file ?: return
        val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
        val stack = error?.let { StringWriter().also { out -> it.printStackTrace(PrintWriter(out)) }.toString() }.orEmpty()
        val entry = "$timestamp $level/$tag: ${message.take(8192)}\n${stack.take(32768)}"
        val task = Runnable {
            try { target.append(entry) } catch (e: Exception) { AndroidLog.e("AppLog", "日志写入失败", e) }
        }
        if (sync) task.run() else writer.execute(task)
    }
}
