package io.github.AlexIllinois2.snub.utils

import android.os.Build
import androidx.annotation.RequiresApi

object HShell {
    private fun getCurrentUserId(): Int = execSU("am get-current-user").second?.trim()?.toIntOrNull() ?: 0

    private val userArg: String
        get() = "--user ${getCurrentUserId()}"

    fun execute(command: String, root: Boolean): Pair<Int, String?> = runCatching {
        ProcessBuilder(if (root) "su" else "sh").redirectErrorStream(true).start().run {
            outputStream.use { it.write((if (root) "$envSetup$command" else command).toByteArray()) }
            // Drain the output before waiting: commands exceeding the pipe buffer (e.g. a full
            // `dumpsys shortcut`) would otherwise deadlock on waitFor, as the child blocks on a
            // full pipe that nothing reads until it exits.
            val output = inputStream.bufferedReader().use { it.readText() }
            val exitCode = waitFor()
            destroy()
            exitCode to output
        }
    }.getOrElse { 1 to it.stackTraceToString() }

    // Root shells on some ROMs (vivo Funtouch 3) clear the environment; the app_process backed
    // commands (pm/am/appops/input) then abort inside libjavacore for want of ANDROID_DATA.
    private val envSetup get() = "export ANDROID_DATA=\"${System.getenv("ANDROID_DATA") ?: "/data"}\"; "

    private fun execSU(command: String) = execute(command, true)

    /**
     * Spawns [command] with root and returns immediately without waiting for its completion,
     * e.g. for background watchdog processes that outlive Hail.
     */
    fun spawnRoot(command: String): Boolean = runCatching {
        ProcessBuilder("su", "-c", command).start()
    }.isSuccess

    val checkSU get() = execSU("whoami").first == 0

    val lockScreen get() = execSU("input keyevent KEYCODE_POWER").first == 0

    fun powerOff(): Boolean = execSU("reboot -p").first == 0

    fun forceStopApp(packageName: String): Boolean = execSU("am force-stop $userArg $packageName").first == 0

    fun setAppDisabled(packageName: String, disabled: Boolean): Boolean {
        execSU("pm ${if (disabled) "disable" else "enable"} $userArg $packageName")
        // su exits 0 even when pm aborts, so judge by the state pm left behind, not by the exit code.
        return HPackages.isAppDisabled(packageName) == disabled
    }

    fun setAppHidden(packageName: String, hidden: Boolean): Boolean =
        execSU("pm ${if (hidden) "hide" else "unhide"} $userArg $packageName").first == 0

    fun setAppSuspended(packageName: String, suspended: Boolean): Boolean =
        execSU("pm ${if (suspended) "suspend" else "unsuspend"} $userArg $packageName").first == 0

    fun uninstallApp(packageName: String) = execSU(
        "pm ${if (HPackages.canUninstallNormally(packageName)) "uninstall" else "uninstall $userArg"} $packageName"
    ).first == 0

    fun reinstallApp(packageName: String) = execSU("pm install-existing $userArg $packageName").first == 0

    @RequiresApi(Build.VERSION_CODES.P)
    fun setAppRestricted(packageName: String, restricted: Boolean) = execSU(
        "appops set $userArg $packageName RUN_ANY_IN_BACKGROUND ${if (restricted) "ignore" else "allow"}"
    ).first == 0
}