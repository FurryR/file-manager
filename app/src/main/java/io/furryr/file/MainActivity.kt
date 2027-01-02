package io.furryr.file

import android.content.Context
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.MotionEvent
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import io.furryr.file.ui.shell.ContentSwipeTracker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import io.furryr.file.AddonHost
import io.furryr.file.crash.CrashActivity
import io.furryr.file.crash.CrashReporter
import io.furryr.file.open.IncomingOpen
import io.furryr.file.open.OpenRequest
import io.furryr.file.open.RevealRequest
import io.furryr.file.addon.api.HostPages
import io.furryr.file.ui.components.AboutDialog
import io.furryr.file.ui.theme.FileManagerTheme
import io.furryr.file.ui.util.OperationNotification

class MainActivity : ComponentActivity() {
    companion object {
        const val ACTION_OPEN_TERMINAL = "io.furryr.file.action.OPEN_TERMINAL"
        const val ACTION_OPEN_ADDONS = "io.furryr.file.action.OPEN_ADDONS"
        const val ACTION_SAFE_MODE = "io.furryr.file.action.SAFE_MODE"
        var pendingReopenOperation = false
    }

    internal var terminalOpenRequest by mutableIntStateOf(0)
        private set

    /** Notification cancel action delivered to the running copy/move. */
    internal var cancelOperationRequest by mutableIntStateOf(0)
        private set

    /** A file or link another app asked this one to show. */
    internal var openRequest by mutableStateOf<OpenRequest?>(null)
        private set

    private var appliedLanguage = AppLocale.SYSTEM

    override fun attachBaseContext(newBase: Context) {
        appliedLanguage = AppLocale.current(newBase)
        super.attachBaseContext(AppLocale.wrap(newBase))
    }

    override fun onResume() {
        super.onResume()
        if (AppLocale.current(this) != appliedLanguage) recreate()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        ContentSwipeTracker.onTouch(ev)
        return super.dispatchTouchEvent(ev)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashReporter.pendingReport(this)?.let { report ->
            startActivity(CrashActivity.intent(this, report))
            finish()
            return
        }
        when (intent?.action) {
            ACTION_OPEN_ADDONS -> {
                // Launcher shortcut: manage addons without loading any plugin code.
                startActivity(
                    android.content.Intent(this, io.furryr.file.ui.screens.AddonsActivity::class.java)
                        .putExtra(io.furryr.file.ui.screens.AddonsActivity.EXTRA_CATALOG_ONLY, true),
                )
                intent?.action = null
                finish()
                return
            }
            ACTION_SAFE_MODE -> {
                if (AddonHost.prepareSafeMode()) {
                    lifecycleScope.launch {
                        runCatching { AddonHost.restart(this@MainActivity, ACTION_SAFE_MODE) }
                            .onFailure { AddonHost.failStartup(it) }
                    }
                    return
                }
                intent?.action = null
            }
        }
        OperationNotification.createChannel(this)
        handleIntent(intent)
        if (intent?.getBooleanExtra("show_operation", false) == true) {
            pendingReopenOperation = true
        }
        if (intent?.getBooleanExtra("cancel_operation", false) == true) {
            cancelOperationRequest++
        }

        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        // chrome://inspect over adb.
        WebView.setWebContentsDebuggingEnabled(true)
        lifecycleScope.launch {
            var worldId: String? = null
            try {
                worldId = withContext(Dispatchers.IO) { AppRuntime.appWorld(this@MainActivity).id }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                AddonHost.failStartup(failure)
            }
            if (isFinishing || isDestroyed) return@launch
            val showAboutOnStart = consumeAboutForVersion(this@MainActivity)
            // The world is built under the launcher's splash screen. The
            // activity draws its first frame only once that work is done, so
            // startup never shows a spinner window of its own.
            setContent {
                var darkTheme by remember { mutableStateOf(prefs.getBoolean("dark_theme", true)) }
                var showAbout by remember { mutableStateOf(showAboutOnStart) }

                FileManagerTheme(darkTheme = darkTheme) {
                    Surface(modifier = Modifier.fillMaxSize()) {
                        AddonShell(worldId) { world ->
                            FileManagerApp(
                                world = world,
                                darkTheme = darkTheme,
                                terminalOpenRequest = terminalOpenRequest,
                                cancelOperationRequest = cancelOperationRequest,
                                openRequest = openRequest,
                                onToggleTheme = {
                                    darkTheme = !darkTheme
                                    prefs.edit().putBoolean("dark_theme", darkTheme).apply()
                                }
                            )
                        }
                    }
                    if (showAbout) {
                        AboutDialog(onDismiss = { showAbout = false })
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        when (intent.action) {
            ACTION_OPEN_ADDONS -> {
                startActivity(
                    android.content.Intent(this, io.furryr.file.ui.screens.AddonsActivity::class.java)
                        .putExtra(io.furryr.file.ui.screens.AddonsActivity.EXTRA_CATALOG_ONLY, true),
                )
                intent.action = null
                return
            }
            ACTION_SAFE_MODE -> {
                if (AddonHost.prepareSafeMode()) {
                    lifecycleScope.launch {
                        runCatching { AddonHost.restart(this@MainActivity, ACTION_SAFE_MODE) }
                            .onFailure { AddonHost.failStartup(it) }
                    }
                    return
                }
                intent.action = null
            }
        }
        handleIntent(intent)
        if (intent.getBooleanExtra("show_operation", false)) {
            pendingReopenOperation = true
        }
        if (intent.getBooleanExtra("cancel_operation", false)) {
            cancelOperationRequest++
        }
    }

    /**
     * Fold one delivered intent into the shell state.
     *
     * The open payload is cleared once read, so an activity recreate shows the
     * pages the shell already restored instead of opening the same file twice;
     * a redelivered intent (after process death) still opens it again.
     */
    private fun handleIntent(intent: android.content.Intent?) {
        if (intent == null) return
        if (intent.action == ACTION_OPEN_TERMINAL) terminalOpenRequest++
        val explicitPath = intent.getStringExtra(HostPages.EXTRA_OPEN_PATH)?.takeIf { it.isNotBlank() }
        val newTab = explicitPath != null &&
            intent.getBooleanExtra(HostPages.EXTRA_OPEN_NEW_TAB, false)
        val reveal = if (explicitPath != null && intent.action == HostPages.ACTION_REVEAL) {
            RevealRequest(explicitPath, intent.getStringExtra(HostPages.EXTRA_REVEAL_PATH))
        } else null
        val addresses = if (reveal == null) {
            (IncomingOpen.addresses(intent) + listOfNotNull(explicitPath)).distinct()
        } else emptyList()
        intent.removeExtra(HostPages.EXTRA_OPEN_PATH)
        intent.removeExtra(HostPages.EXTRA_OPEN_NEW_TAB)
        intent.removeExtra(HostPages.EXTRA_REVEAL_PATH)
        if (addresses.isEmpty() && reveal == null) return
        openRequest = OpenRequest(++openRequestId, addresses, newTab, reveal)
        intent.data = null
        intent.clipData = null
        intent.removeExtra(android.content.Intent.EXTRA_STREAM)
    }

    private var openRequestId = 0
}

private const val AboutPrefs = "about"
private const val AboutShownVersion = "shown_version"

@Suppress("DEPRECATION")
private fun versionCode(context: Context): Long {
    val info = context.packageManager.getPackageInfo(context.packageName, 0)
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        info.longVersionCode
    } else {
        info.versionCode.toLong()
    }
}

/** The About card is shown once per installed version: first install and every update. */
private fun consumeAboutForVersion(context: Context): Boolean {
    val prefs = context.getSharedPreferences(AboutPrefs, Context.MODE_PRIVATE)
    val current = runCatching { versionCode(context) }.getOrNull() ?: return false
    if (prefs.getLong(AboutShownVersion, 0L) >= current) return false
    prefs.edit().putLong(AboutShownVersion, current).apply()
    return true
}
