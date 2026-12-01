package io.github.AlexIllinois2.snub.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log
import io.github.AlexIllinois2.snub.BuildConfig
import io.github.AlexIllinois2.snub.HailApp.Companion.app
import io.github.AlexIllinois2.snub.app.AppManager
import io.github.AlexIllinois2.snub.app.HailData
import io.github.AlexIllinois2.snub.utils.HPackages
import io.github.AlexIllinois2.snub.utils.HShortcuts
import io.github.AlexIllinois2.snub.utils.TempUnfrozenList

/**
 * Debug-only CLI test interface, driven with adb instead of simulated touches:
 *
 *   adb shell am broadcast -a snub.cli.shortcuts \
 *     -n io.github.AlexIllinois2.snub/io.github.AlexIllinois2.snub.debug.CliTestReceiver
 *   adb logcat -d -s SnubCli
 *
 * Dumps every step of the "add all to home screen" candidate computation — current launcher,
 * per-source pinned sets (precise dumpsys view vs SDK union fallback), and the per-app filter
 * decisions — so behavior can be inspected without touching the UI.
 *
 * Compiled only into debug builds (manifest lives in src/debug), never shipped in releases.
 */
class CliTestReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync() // dumpsys + su can take seconds; keep the process alive
        Thread {
            try {
                when (intent.action) {
                    ACTION_SHORTCUTS -> dumpShortcuts()
                    else -> Log.i(TAG, "Unknown action: ${intent.action}")
                }
            } catch (e: Throwable) {
                Log.e(TAG, "Command failed", e)
            } finally {
                pending.finish()
            }
        }.start()
    }

    private fun dumpShortcuts() {
        val start = System.currentTimeMillis()
        val launcher = HShortcuts.currentLauncherPackage
        Log.i(TAG, "launcher=$launcher (+${System.currentTimeMillis() - start}ms)")

        val dumpsysPinned = HShortcuts.dumpsysPinnedPackages()
        Log.i(TAG, "dumpsysPinned=${dumpsysPinned?.size ?: "null(fallback)"} $dumpsysPinned (+${System.currentTimeMillis() - start}ms)")
        val unionPinned = HShortcuts.pinnedShortcutPackages()
        Log.i(TAG, "unionPinned=${unionPinned.size} $unionPinned")
        val pinned = dumpsysPinned ?: unionPinned

        Log.i(TAG, "checkedList=${HailData.checkedList.size} tempUnfrozen=${TempUnfrozenList.snapshot().keys}")
        val eligible = mutableListOf<String>()
        HailData.checkedList.forEach { info ->
            val pkg = info.packageName
            val frozen = AppManager.isAppFrozen(pkg)
            val temp = pkg in TempUnfrozenList.snapshot()
            val notRemoved = !HPackages.isAppRemoved(pkg)
            val hasLauncher = pkg.hasLauncherActivity()
            val isPinned = pkg in pinned
            Log.i(TAG, "candidate=$pkg frozen=$frozen temp=$temp notRemoved=$notRemoved hasLauncher=$hasLauncher pinned=$isPinned")
            if (pkg != BuildConfig.APPLICATION_ID && notRemoved && (frozen || temp) && hasLauncher && !isPinned)
                eligible.add(pkg)
        }
        Log.i(TAG, "eligible(${eligible.size})=$eligible (+total ${System.currentTimeMillis() - start}ms)")
    }

    private fun String.hasLauncherActivity(): Boolean =
        app.packageManager.queryIntentActivities(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(this),
            PackageManager.MATCH_DISABLED_COMPONENTS or PackageManager.MATCH_UNINSTALLED_PACKAGES
                    or PackageManager.MATCH_DISABLED_UNTIL_USED_COMPONENTS
        ).isNotEmpty()

    companion object {
        private const val TAG = "SnubCli"
        const val ACTION_SHORTCUTS = "snub.cli.shortcuts"
    }
}
