package dev.pov.tv

import android.os.Process
import android.os.SystemClock
import android.util.Log

/** Debug builds only: how long after the process started each step of opening Cameo happened (logcat "CameoStart"). */
internal object CameoStartTrace {
    private val seen = HashSet<String>()

    fun mark(step: String) {
        if (!BuildConfig.DEBUG || !synchronized(seen) { seen.add(step) }) return
        Log.e("CameoStart", "$step ${SystemClock.uptimeMillis() - Process.getStartUptimeMillis()} ms")
    }
}
