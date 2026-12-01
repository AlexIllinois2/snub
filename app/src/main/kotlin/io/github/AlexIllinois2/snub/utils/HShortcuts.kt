package io.github.AlexIllinois2.snub.utils

import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.os.Build
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import io.github.AlexIllinois2.snub.BuildConfig
import io.github.AlexIllinois2.snub.HailApp.Companion.app
import io.github.AlexIllinois2.snub.R
import io.github.AlexIllinois2.snub.app.AppInfo
import io.github.AlexIllinois2.snub.app.HailApi
import io.github.AlexIllinois2.snub.app.HailData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.zhanghai.android.appiconloader.AppIconLoader

object HShortcuts {
    private val iconLoader by lazy {
        AppIconLoader(
            app.resources.getDimensionPixelSize(R.dimen.app_icon_size),
            HailData.synthesizeAdaptiveIcons,
            app
        )
    }

    fun addPinShortcut(icon: Drawable, id: String, label: CharSequence, intent: Intent) {
        addPinShortcut(getDrawableIcon(icon), id, label, intent)
    }

    fun addPinShortcut(appInfo: AppInfo, id: String, label: CharSequence, intent: Intent) {
        appInfo.applicationInfo?.let {
            val icon = IconPack.loadIcon(it.packageName) ?: iconLoader.loadIcon(it)
            addPinShortcut(IconCompat.createWithBitmap(icon), id, label, intent)
        } ?: run {
            addPinShortcut(app.packageManager.defaultActivityIcon, id, label, intent)
        }
    }

    private fun addPinShortcut(icon: IconCompat, id: String, label: CharSequence, intent: Intent) {
        if (!requestPinShortcut(icon, id, label, intent)) HUI.showToast(
            R.string.operation_failed, app.getString(R.string.action_add_pin_shortcut)
        )
    }

    /**
     * Requests the launcher to pin the shortcut.
     * @return whether the request was submitted to the launcher;
     * whether the user confirmed it afterwards is unknown to the system.
     */
    fun requestPinShortcut(icon: IconCompat, id: String, label: CharSequence, intent: Intent): Boolean =
        runCatching {
            ShortcutManagerCompat.isRequestPinShortcutSupported(app) && ShortcutManagerCompat.requestPinShortcut(
                app,
                ShortcutInfoCompat.Builder(app, id).setIcon(icon).setShortLabel(label).setIntent(intent).build(),
                null
            )
        }.getOrDefault(false)

    /**
     * Requests pin shortcuts that unfreeze and launch apps, one by one, calling [awaitNext]
     * after each submission, so that the launcher's confirmation dialog for the current
     * request gets handled before the next one replaces it.
     * Uninstalled apps are skipped; aborts when [shouldContinue] returns false
     * or the launcher rejects a request (e.g. no home screen app).
     *
     * @return the number of submitted requests.
     */
    suspend fun requestBatchPinShortcuts(
        apps: List<AppInfo>,
        onProgress: (requested: Int, total: Int) -> Unit,
        awaitNext: suspend () -> Unit,
        shouldContinue: () -> Boolean
    ): Int {
        var requested = 0
        for (appInfo in apps) {
            if (!shouldContinue()) break
            val pkg = appInfo.packageName
            val applicationInfo = appInfo.applicationInfo ?: continue // Ghost data of uninstalled apps
            val submitted = withContext(Dispatchers.Default) {
                val icon = IconPack.loadIcon(pkg) ?: iconLoader.loadIcon(applicationInfo)
                requestPinShortcut(
                    IconCompat.createWithBitmap(icon), pkg, appInfo.name,
                    HailApi.getIntentForPackage(HailApi.ACTION_LAUNCH, pkg)
                )
            }
            if (!submitted) break
            onProgress(++requested, apps.size)
            awaitNext()
        }
        return requested
    }

    /**
     * Packages of Hail's launch shortcuts currently pinned on the home screens of the current
     * default launcher, detected through generic system interfaces only — no launcher package
     * is hard-coded anywhere. Apps among these already have their icon on the desktop, and
     * re-requesting their shortcuts would only duplicate it.
     *
     * The publisher-facing [ShortcutManagerCompat] view reports the union of pins from ALL
     * launchers: it reflects unpinning (a removed icon drops its pin) but not launcher switches,
     * so a pin left over from a previously used launcher would wrongly count as present. The
     * precise per-launcher view is therefore read from the system shortcut service dump, where
     * pins are grouped by launcher, and the union is only the fallback when the dump cannot be
     * read or parsed.
     *
     * Must be called off the main thread.
     *
     * @return the target packages; empty where pinning is unsupported (below Android O).
     */
    fun pinnedLaunchPackages(): Set<String> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return emptySet()
        return dumpsysPinnedPackages() ?: pinnedShortcutPackages()
    }

    /**
     * Pins held by the current default launcher, parsed from the shortcut service dump.
     * The dump groups pins under `Launcher: <pkg>` sections with `Pinned: <pkg>` lines inside
     * `Package: <publisher>` blocks.
     *
     * @return the target packages, or null when the dump is unreadable (no elevated shell) or
     * does not contain the expected structure, so that the caller can fall back to the union view.
     */
    internal fun dumpsysPinnedPackages(): Set<String>? {
        val launcher = currentLauncherPackage ?: return null
        val dump = HShell.execute("dumpsys shortcut", true).second ?: return null
        var sectionLauncher: String? = null
        var publisher: String? = null
        var launcherSectionFound = false
        val pinned = mutableSetOf<String>()
        dump.lineSequence().forEach { line ->
            val trimmed = line.trimStart()
            when {
                trimmed.startsWith("Launcher: ") -> {
                    sectionLauncher = trimmed.removePrefix("Launcher: ").substringBefore(' ')
                    publisher = null
                    launcherSectionFound = launcherSectionFound || sectionLauncher == launcher
                }

                trimmed.startsWith("Package: ") ->
                    publisher = trimmed.removePrefix("Package: ").substringBefore(' ')

                trimmed.startsWith("Pinned: ") -> if (sectionLauncher == launcher && publisher == BuildConfig.APPLICATION_ID) {
                    pinned.add(trimmed.removePrefix("Pinned: ").substringBefore(' '))
                }
            }
        }
        return if (launcherSectionFound) pinned else null
    }

    /**
     * Packages of Hail's own pinned launch shortcuts, queried through the publisher-facing
     * [ShortcutManagerCompat] interface: pins are reported back to the shortcut's owner regardless
     * of which launcher holds them, which makes this the union of all launchers' pins.
     */
    internal fun pinnedShortcutPackages(): Set<String> = runCatching {
        ShortcutManagerCompat.getShortcuts(app, ShortcutManagerCompat.FLAG_MATCH_PINNED)
            .mapNotNull { shortcut ->
                if (shortcut.intent.action == HailApi.ACTION_LAUNCH)
                    shortcut.intent.getStringExtra(HailData.KEY_PACKAGE) ?: shortcut.id
                else null // Shortcuts for Hail's own actions, not for individual apps
            }.toSet()
    }.getOrDefault(emptySet())

    /**
     * The package of the current default home app, resolved generically through the home intent;
     * null when no default is set (the picker itself would be resolved) or resolution fails.
     */
    internal val currentLauncherPackage: String?
        get() = runCatching {
            app.packageManager.resolveActivity(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
                PackageManager.MATCH_DEFAULT_ONLY
            )?.activityInfo?.packageName?.takeUnless { it.startsWith("com.android.internal.app") }
        }.getOrNull()

    fun addDynamicShortcut(packageName: String) {
        if (HailData.biometricLogin) return
        val applicationInfo = HPackages.getApplicationInfoOrNull(packageName)
        val shortcut =
            ShortcutInfoCompat.Builder(app, packageName.hashCode().toString()) // Make id different from pin
                .setIcon(IconCompat.createWithBitmap(applicationInfo?.let {
                    IconPack.loadIcon(it.packageName) ?: iconLoader.loadIcon(it)
                } ?: getBitmapFromDrawable(
                    app.packageManager.defaultActivityIcon
                ))).setShortLabel(
                    applicationInfo?.loadLabel(app.packageManager) ?: packageName
                ).setIntent(HailApi.getIntentForPackage(HailApi.ACTION_LAUNCH, packageName)).build()
        ShortcutManagerCompat.pushDynamicShortcut(app, shortcut)
        addDynamicShortcutAction(HailData.dynamicShortcutAction)
    }

    fun addDynamicShortcutAction(action: String) {
        if (action == HailData.ACTION_NONE) return
        val id = when (action) {
            HailData.ACTION_FREEZE_ALL -> HailApi.ACTION_FREEZE_ALL
            HailData.ACTION_FREEZE_NON_WHITELISTED -> HailApi.ACTION_FREEZE_NON_WHITELISTED
            HailData.ACTION_LOCK -> HailApi.ACTION_LOCK
            HailData.ACTION_LOCK_FREEZE -> HailApi.ACTION_LOCK_FREEZE
            else -> HailApi.ACTION_UNFREEZE_ALL
        }
        val icon = when (action) {
            HailData.ACTION_FREEZE_ALL, HailData.ACTION_FREEZE_NON_WHITELISTED -> R.drawable.ic_round_frozen_shortcut
            HailData.ACTION_LOCK, HailData.ACTION_LOCK_FREEZE -> R.drawable.ic_outline_lock_shortcut
            else -> R.drawable.ic_round_unfrozen_shortcut
        }
        val label = when (action) {
            HailData.ACTION_FREEZE_ALL -> R.string.action_freeze_all
            HailData.ACTION_FREEZE_NON_WHITELISTED -> R.string.action_freeze_non_whitelisted
            HailData.ACTION_LOCK -> R.string.action_lock
            HailData.ACTION_LOCK_FREEZE -> R.string.action_lock_freeze
            else -> R.string.action_unfreeze_all
        }
        val shortcut = ShortcutInfoCompat.Builder(app, id).setIcon(
            getDrawableIcon(
                AppCompatResources.getDrawable(
                    app, icon
                )!!
            )
        ).setShortLabel(app.getString(label)).setIntent(Intent(id)).build()
        ShortcutManagerCompat.pushDynamicShortcut(app, shortcut)
    }

    fun removeAllDynamicShortcuts() {
        ShortcutManagerCompat.removeAllDynamicShortcuts(app)
    }

    private fun getDrawableIcon(drawable: Drawable): IconCompat =
        IconCompat.createWithBitmap(getBitmapFromDrawable(drawable))

    private fun getBitmapFromDrawable(drawable: Drawable): Bitmap = Bitmap.createBitmap(
        drawable.intrinsicWidth, drawable.intrinsicHeight, Bitmap.Config.ARGB_8888
    ).also {
        with(Canvas(it)) {
            drawable.setBounds(0, 0, width, height)
            drawable.draw(this)
        }
    }
}