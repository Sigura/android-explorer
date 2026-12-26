package com.mediaviewer.platform

/** Logcat behind [Log]. */
object AndroidLog : LogSink {
    override fun d(tag: String, msg: String, t: Throwable?) {
        if (t == null) android.util.Log.d(tag, msg) else android.util.Log.d(tag, msg, t)
    }

    override fun w(tag: String, msg: String, t: Throwable?) {
        if (t == null) android.util.Log.w(tag, msg) else android.util.Log.w(tag, msg, t)
    }

    override fun e(tag: String, msg: String, t: Throwable?) {
        if (t == null) android.util.Log.e(tag, msg) else android.util.Log.e(tag, msg, t)
    }
}

/** android.os.SystemClock behind [SystemClock]. */
object AndroidClock : Clock {
    override fun uptimeMillis(): Long = android.os.SystemClock.uptimeMillis()
    override fun elapsedRealtime(): Long = android.os.SystemClock.elapsedRealtime()
}
