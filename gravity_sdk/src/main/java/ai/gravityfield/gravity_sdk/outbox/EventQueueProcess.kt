package ai.gravityfield.gravity_sdk.outbox

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.os.Build
import android.os.Process
import java.io.File

/**
 * Which process of the app owns the offline event queue (A6, decision В1): only the main one,
 * whose name is the application's process name. Another process (`android:process=":push"`, a
 * service in its own process) sends each event once, online, and never reads or writes the queue
 * files, which have one fixed `.tmp` name per namespace and are not safe across processes.
 */
internal object EventQueueProcess {
    /** A process name and whether it came from `/proc/self/cmdline`, whose argv may be truncated. */
    private class Found(val name: String, val fromCommandLine: Boolean)

    @Volatile private var current: Found? = null

    /** Tests: what `/proc/self/cmdline` holds. */
    @Volatile internal var readCommandLine: () -> ByteArray = { File("/proc/self/cmdline").readBytes() }

    /** Tests: forgets the name found for this process. */
    internal fun resetForTests() { current = null }

    /**
     * Whether [currentName] is the app's main process (`applicationInfo.processName`, or the package
     * name when it has none). A name that cannot be found counts as main. A name read from
     * `/proc/self/cmdline` may have been cut short in argv, so it counts as main when the main
     * process name starts with it.
     */
    fun isMain(context: Context, currentName: () -> String? = { currentProcessName(context) }): Boolean {
        val name = currentName() ?: return true
        val main = context.applicationInfo.processName ?: context.packageName
        if (name == main) return true
        val found = current
        return found != null && found.fromCommandLine && found.name == name && main.startsWith(name)
    }

    /**
     * The name of this process: [Application.getProcessName] from API 28, before it this pid's
     * entry in [ActivityManager.getRunningAppProcesses], then `/proc/self/cmdline`; null when none
     * gives one. Found once per process.
     */
    fun currentProcessName(context: Context): String? {
        current?.let { return it.name }
        val found = runCatching { fromApplication() }.getOrNull()?.let { Found(it, false) }
            ?: runCatching { fromActivityManager(context) }.getOrNull()?.let { Found(it, false) }
            ?: runCatching { nameFromCommandLine(readCommandLine()) }.getOrNull()?.let { Found(it, true) }
        current = found
        return found?.name
    }

    private fun fromApplication(): String? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) Application.getProcessName()?.takeIf { it.isNotBlank() } else null

    private fun fromActivityManager(context: Context): String? {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return null
        val pid = Process.myPid()
        return manager.runningAppProcesses?.firstOrNull { it.pid == pid }?.processName?.takeIf { it.isNotBlank() }
    }

    /** The first NUL-terminated argument of a `/proc/<pid>/cmdline`, or null when it is empty. */
    internal fun nameFromCommandLine(bytes: ByteArray): String? {
        val end = bytes.indexOf(0.toByte()).let { if (it < 0) bytes.size else it }
        return String(bytes, 0, end, Charsets.UTF_8).trim().takeIf { it.isNotEmpty() }
    }
}
