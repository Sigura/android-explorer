package com.mediaviewer.platform

/** Where [Log] lines go: logcat in the Android app. */
interface LogSink {
    fun d(tag: String, msg: String, t: Throwable?)
    fun w(tag: String, msg: String, t: Throwable?)
    fun e(tag: String, msg: String, t: Throwable?)
}

/** The app's logging calls; lines are dropped until the app sets [sink] (and in JVM tests). */
object Log {
    @Volatile var sink: LogSink? = null

    fun d(tag: String, msg: String, t: Throwable? = null) {
        sink?.d(tag, msg, t)
    }

    fun w(tag: String, msg: String, t: Throwable? = null) {
        sink?.w(tag, msg, t)
    }

    fun e(tag: String, msg: String, t: Throwable? = null) {
        sink?.e(tag, msg, t)
    }
}
