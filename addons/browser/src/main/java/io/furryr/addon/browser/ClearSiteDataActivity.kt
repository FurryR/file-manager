package io.furryr.addon.browser

import android.content.Context
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewDatabase
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.furryr.file.addon.AddonActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.coroutines.resume

/** What the clear-data page is about to clear. */
private enum class SiteDataAction { COOKIES, SITE, CACHE, ALL }

/**
 * Browse → Clear browsing data. Shows the WebView storage footprint and clears
 * cookies, site storage or the cache. Editing individual site cookies lives on
 * [SiteDataActivity].
 */
class ClearSiteDataActivity : AddonActivity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(BrowserLocale.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        setContent {
            BrowserTheme(darkTheme = prefs.getBoolean("dark_theme", true)) {
                ClearSiteDataPage(onBack = { finish() })
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ClearSiteDataPage(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var size by remember { mutableStateOf<Long?>(null) }
    var pending by remember { mutableStateOf<SiteDataAction?>(null) }
    var busy by remember { mutableStateOf(false) }

    fun clear(action: SiteDataAction) {
        if (busy) return
        // Set the guard before the coroutine starts: the dialog closes first, so
        // the rows are briefly tappable again and could enqueue a second clear.
        busy = true
        scope.launch {
            try {
                when (action) {
                    SiteDataAction.COOKIES -> clearCookies()
                    SiteDataAction.SITE -> clearSiteData(context)
                    SiteDataAction.CACHE -> clearWebCache(context)
                    SiteDataAction.ALL -> {
                        clearCookies()
                        clearSiteData(context)
                        clearWebCache(context)
                    }
                }
                // The Chromium cookie/store/network threads finish their deletes
                // after these calls return. Measuring immediately reported the
                // pre-delete footprint, which looked like a no-op and forced a
                // second tap. Let the writes settle, then measure.
                delay(500)
                size = withContext(Dispatchers.IO) { webViewDataSize(context) }
            } finally {
                busy = false
            }
            Toast.makeText(context, R.string.site_data_cleared, Toast.LENGTH_SHORT).show()
        }
    }

    LaunchedEffect(Unit) {
        size = withContext(Dispatchers.IO) { webViewDataSize(context) }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings_clear_data)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState()),
        ) {
            BrowserSettingsSection(stringResource(R.string.site_data_usage))
            Text(
                text = size?.let(::formatSize) ?: stringResource(R.string.site_data_calculating),
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
            BrowserSettingsDivider()

            BrowserSettingsSection(stringResource(R.string.site_data_clear_section))
            BrowserSettingsRow(
                title = stringResource(R.string.site_data_clear_cookies),
                summary = stringResource(R.string.site_data_clear_cookies_desc),
                enabled = !busy,
                onClick = { pending = SiteDataAction.COOKIES },
            )
            BrowserSettingsDivider()
            BrowserSettingsRow(
                title = stringResource(R.string.site_data_clear_site),
                summary = stringResource(R.string.site_data_clear_site_desc),
                enabled = !busy,
                onClick = { pending = SiteDataAction.SITE },
            )
            BrowserSettingsDivider()
            BrowserSettingsRow(
                title = stringResource(R.string.site_data_clear_cache),
                summary = stringResource(R.string.site_data_clear_cache_desc),
                enabled = !busy,
                onClick = { pending = SiteDataAction.CACHE },
            )
            BrowserSettingsDivider()
            BrowserSettingsRow(
                title = stringResource(R.string.site_data_clear_all),
                summary = stringResource(R.string.site_data_clear_all_desc),
                enabled = !busy,
                destructive = true,
                onClick = { pending = SiteDataAction.ALL },
            )
            BrowserSettingsDivider()
            Spacer(Modifier.height(24.dp))
        }
    }

    pending?.let { action ->
        val label = stringResource(
            when (action) {
                SiteDataAction.COOKIES -> R.string.site_data_clear_cookies
                SiteDataAction.SITE -> R.string.site_data_clear_site
                SiteDataAction.CACHE -> R.string.site_data_clear_cache
                SiteDataAction.ALL -> R.string.site_data_clear_all
            },
        )
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text(label) },
            text = { Text(stringResource(R.string.site_data_confirm_message, label)) },
            dismissButton = {
                TextButton(onClick = { pending = null }) {
                    Text(stringResource(R.string.cancel))
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    pending = null
                    clear(action)
                }) {
                    Text(stringResource(R.string.confirm))
                }
            },
        )
    }
}

private suspend fun clearCookies() {
    // removeAllCookies is asynchronous: the null callback discarded the only
    // completion signal, so the caller measured before the delete landed.
    // Wait for the callback (bounded) and then flush to disk.
    suspendCancellableCoroutine { continuation ->
        CookieManager.getInstance().removeAllCookies {
            if (continuation.isActive) continuation.resume(Unit)
        }
    }
    CookieManager.getInstance().flush()
}

private fun clearSiteData(context: Context) {
    WebStorage.getInstance().deleteAllData()
    // API 35 stopped storing form data; older versions still hold it.
    @Suppress("DEPRECATION")
    WebViewDatabase.getInstance(context).clearFormData()
    WebViewDatabase.getInstance(context).clearHttpAuthUsernamePassword()
}

private fun clearWebCache(context: Context) {
    // The cache lives in the process-wide Chromium profile, so the instance's
    // clearCache is the documented path (the static call was removed in API 30).
    // A short-lived instance must be destroyed; otherwise its profile keeps
    // writing files under app_webview and the size never drops.
    @Suppress("DEPRECATION")
    WebView(context).apply {
        clearCache(true)
        destroy()
    }
}

private fun webViewDataSize(context: Context): Long =
    directorySize(File(context.dataDir, "app_webview")) +
        directorySize(File(context.cacheDir, "WebView"))

private fun directorySize(file: File): Long {
    if (!file.exists()) return 0L
    if (file.isFile) return file.length()
    return file.listFiles().orEmpty().sumOf(::directorySize)
}

private val trailingZeros = Regex("\\.?0+$")
private val sizeUnits = listOf("KiB", "MiB", "GiB", "TiB")

private fun formatSize(bytes: Long): String {
    if (bytes < 1024) return "${bytes}B"
    var value = bytes.toDouble()
    var unit = "B"
    for (candidate in sizeUnits) {
        value /= 1024.0
        if (value < 1024.0 || candidate == sizeUnits.last()) {
            unit = candidate
            break
        }
    }
    val stripped = "%.2f".format(Locale.ROOT, value).replace(trailingZeros, "")
    return "$stripped$unit"
}
