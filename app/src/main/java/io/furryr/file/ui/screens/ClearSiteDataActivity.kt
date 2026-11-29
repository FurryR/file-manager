package io.furryr.file.ui.screens

import android.content.Context
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewDatabase
import android.widget.Toast
import androidx.activity.ComponentActivity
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
import androidx.compose.material3.Surface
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
import io.furryr.file.AppLocale
import io.furryr.file.R
import io.furryr.file.ui.icons.Icons
import io.furryr.file.ui.theme.FileManagerTheme
import io.furryr.file.ui.util.formatSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** What the clear-data page is about to clear. */
private enum class SiteDataAction { COOKIES, SITE, CACHE, ALL }

/**
 * Browse → Clear browsing data. Shows the WebView storage footprint and clears
 * cookies, site storage or the cache. Editing individual site cookies lives on
 * [SiteDataActivity].
 */
class ClearSiteDataActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocale.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        setContent {
            FileManagerTheme(darkTheme = prefs.getBoolean("dark_theme", true)) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    ClearSiteDataPage(onBack = { finish() })
                }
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
        scope.launch {
            busy = true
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
            SettingsSection(stringResource(R.string.site_data_usage))
            Text(
                text = size?.let(::formatSize) ?: stringResource(R.string.site_data_calculating),
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
            SettingsDivider()

            SettingsSection(stringResource(R.string.site_data_clear_section))
            SettingsValueRow(
                title = stringResource(R.string.site_data_clear_cookies),
                value = stringResource(R.string.site_data_clear_cookies_desc),
                enabled = !busy,
                onClick = { pending = SiteDataAction.COOKIES },
            )
            SettingsDivider()
            SettingsValueRow(
                title = stringResource(R.string.site_data_clear_site),
                value = stringResource(R.string.site_data_clear_site_desc),
                enabled = !busy,
                onClick = { pending = SiteDataAction.SITE },
            )
            SettingsDivider()
            SettingsValueRow(
                title = stringResource(R.string.site_data_clear_cache),
                value = stringResource(R.string.site_data_clear_cache_desc),
                enabled = !busy,
                onClick = { pending = SiteDataAction.CACHE },
            )
            SettingsDivider()
            SettingsValueRow(
                title = stringResource(R.string.site_data_clear_all),
                value = stringResource(R.string.site_data_clear_all_desc),
                enabled = !busy,
                destructive = true,
                onClick = { pending = SiteDataAction.ALL },
            )
            SettingsDivider()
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

private fun clearCookies() {
    CookieManager.getInstance().removeAllCookies(null)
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
    WebView(context).clearCache(true)
}

private fun webViewDataSize(context: Context): Long =
    directorySize(File(context.dataDir, "app_webview")) +
        directorySize(File(context.cacheDir, "WebView"))

private fun directorySize(file: File): Long {
    if (!file.exists()) return 0L
    if (file.isFile) return file.length()
    return file.listFiles().orEmpty().sumOf(::directorySize)
}
