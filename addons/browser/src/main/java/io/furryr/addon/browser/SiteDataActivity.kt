package io.furryr.addon.browser

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.webkit.CookieManager
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.furryr.file.addon.AddonActivity
import io.furryr.file.addon.api.BookmarkAccess
import io.furryr.file.addon.api.FileWorlds
import io.furryr.file.addon.api.location.LocationSupport
import io.furryr.file.home.HomeEntryKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Bookmark and history access installed by [BrowserAddon] at registration time. */
internal object BrowserSiteData {
    var bookmarks: BookmarkAccess? by io.furryr.file.addon.api.AddonSlot(null)
}

/** Cookies stored for one origin. */
private data class SiteCookies(val url: String, val host: String, val cookies: String) {
    val count: Int get() = cookiePairs(cookies).size
}

/** One cookie as the editor shows it. */
private data class CookieDraft(val name: String, val value: String)

/**
 * Browse → Site data. Edits the cookies of a known website.
 *
 * Android exposes no API that enumerates every stored cookie, so the editable
 * websites are the http(s) addresses the browser knows: recent visits,
 * bookmarks and pinned web locations, plus any site the user adds here.
 * Clearing cookies, site storage or the cache lives on its own page
 * ([ClearSiteDataActivity]).
 */
class SiteDataActivity : AddonActivity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(BrowserLocale.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        setContent {
            BrowserTheme(darkTheme = prefs.getBoolean("dark_theme", true)) {
                SiteDataPage(onBack = { finish() })
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SiteDataPage(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var sites by remember { mutableStateOf<List<SiteCookies>?>(null) }
    var editing by remember { mutableStateOf<SiteCookies?>(null) }
    var showAddSite by remember { mutableStateOf(false) }

    fun save(site: SiteCookies, raw: String) {
        scope.launch {
            withContext(Dispatchers.IO) { saveSiteCookies(site.url, raw) }
            sites = withContext(Dispatchers.IO) { readSites(knownOrigins(context)) }
            Toast.makeText(context, R.string.site_data_saved, Toast.LENGTH_SHORT).show()
        }
    }

    fun openEditor(url: String) {
        val site = readSites(listOf(url)).firstOrNull() ?: return
        editing = site
    }

    // Cookies may be cleared from the clear-data page while this one is paused.
    LifecycleResumeEffect(Unit) {
        scope.launch {
            val origins = knownOrigins(context)
            sites = withContext(Dispatchers.IO) { readSites(origins) }
        }
        onPauseOrDispose { }
    }

    val open = editing
    if (open != null) {
        CookieEditorPage(
            site = open,
            onBack = { editing = null },
            onSave = { raw ->
                editing = null
                save(open, raw)
            },
            onDeleteAll = {
                editing = null
                save(open, "")
            },
        )
        return
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings_site_data)) },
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
            BrowserSettingsSection(stringResource(R.string.site_data_sites))
            val known = sites
            when {
                known == null -> SiteDataMessage(stringResource(R.string.site_data_calculating))
                known.isEmpty() -> SiteDataMessage(stringResource(R.string.site_data_no_sites))
                else -> known.forEach { site ->
                    BrowserSettingsRow(
                        title = site.host,
                        summary = stringResource(R.string.site_data_cookies_count, site.count),
                        onClick = { editing = site },
                    )
                    BrowserSettingsDivider()
                }
            }
            BrowserSettingsRow(
                title = stringResource(R.string.site_data_add_site),
                summary = stringResource(R.string.site_data_add_site_desc),
                onClick = { showAddSite = true },
            )
            BrowserSettingsDivider()
            Spacer(Modifier.height(24.dp))
        }
    }

    if (showAddSite) {
        BrowserSettingsInputDialog(
            title = stringResource(R.string.site_data_add_site),
            label = stringResource(R.string.site_data_url),
            initialValue = "",
            onDismiss = { showAddSite = false },
            onConfirm = { value ->
                showAddSite = false
                val origin = siteOrigin(value) ?: run {
                    Toast.makeText(context, R.string.site_data_invalid_url, Toast.LENGTH_SHORT).show()
                    return@BrowserSettingsInputDialog
                }
                openEditor(origin)
            },
        )
    }
}

/**
 * Full-page cookie editor: one row per cookie, so a site with a dozen cookies
 * stays readable without a wrapped `name=value; …` text field.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CookieEditorPage(
    site: SiteCookies,
    onBack: () -> Unit,
    onSave: (String) -> Unit,
    onDeleteAll: () -> Unit,
) {
    val drafts = remember(site.url) {
        mutableStateListOf<CookieDraft>().apply {
            cookiePairs(site.cookies).forEach { (name, value) -> add(CookieDraft(name, value)) }
        }
    }
    var confirmDelete by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = site.host,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = site.url,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                    }
                },
                actions = {
                    IconButton(onClick = { onSave(encodeCookies(drafts)) }) {
                        Icon(
                            Icons.Filled.Done,
                            contentDescription = stringResource(R.string.done),
                        )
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
            if (drafts.isEmpty()) {
                SiteDataMessage(stringResource(R.string.site_data_no_cookies))
            }
            drafts.forEachIndexed { index, cookie ->
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = cookie.name,
                            onValueChange = {
                                drafts[index] = cookie.copy(name = sanitizeCookieName(it))
                            },
                            label = { Text(stringResource(R.string.site_data_cookie_name)) },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(onClick = { drafts.removeAt(index) }) {
                            Icon(
                                Icons.Filled.Delete,
                                contentDescription = stringResource(R.string.delete),
                                tint = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                    OutlinedTextField(
                        value = cookie.value,
                        onValueChange = { drafts[index] = cookie.copy(value = it) },
                        label = { Text(stringResource(R.string.site_data_cookie_value)) },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp),
                    )
                }
                BrowserSettingsDivider()
            }
            TextButton(
                onClick = { drafts.add(CookieDraft("", "")) },
                modifier = Modifier.padding(start = 8.dp),
            ) {
                Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.site_data_add_cookie))
            }
            TextButton(
                onClick = { confirmDelete = true },
                colors = ButtonDefaults.textButtonColors(
                    contentColor = MaterialTheme.colorScheme.error,
                ),
                modifier = Modifier.padding(start = 8.dp),
            ) {
                Icon(Icons.Filled.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.site_data_clear_cookies))
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(R.string.site_data_clear_cookies)) },
            text = { Text(stringResource(R.string.site_data_delete_site_confirm, site.host)) },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    onDeleteAll()
                }) {
                    Text(stringResource(R.string.confirm))
                }
            },
        )
    }
}

@Composable
private fun SiteDataMessage(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
    )
}

@Composable
private fun BrowserSettingsInputDialog(
    title: String,
    label: String,
    initialValue: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var value by remember(initialValue) { mutableStateOf(initialValue) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = value,
                onValueChange = { value = it },
                label = { Text(label) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(value) }) {
                Text(stringResource(R.string.confirm))
            }
        },
    )
}

private fun encodeCookies(drafts: List<CookieDraft>): String = drafts
    .filter { it.name.isNotBlank() }
    .joinToString("; ") { "${it.name}=${it.value}" }

/** Cookie names cannot carry separators or whitespace. */
private fun sanitizeCookieName(raw: String): String =
    raw.filterNot { it.isWhitespace() || it == '=' || it == ';' || it == ',' }

private fun knownOrigins(context: Context): List<String> {
    val urls = linkedSetOf<String>()
    val bookmarks = BrowserSiteData.bookmarks ?: return emptyList()
    for (entry in bookmarks.recent() + bookmarks.bookmarks()) {
        if (entry.kind == HomeEntryKind.WEB) urls.add(entry.location)
    }
    val provider = FileWorlds.app()?.files?.vfs?.provider("https")
    val support = provider as? LocationSupport
    support?.entries(context)?.forEach { entry -> urls.add(entry.root) }
    return urls.mapNotNull(::siteOrigin).distinct().sorted()
}

private fun siteOrigin(raw: String): String? {
    val uri = runCatching { Uri.parse(raw.trim()) }.getOrNull() ?: return null
    val scheme = uri.scheme?.lowercase() ?: return null
    if (scheme != "http" && scheme != "https") return null
    val authority = uri.authority?.takeIf { it.isNotBlank() } ?: return null
    return "$scheme://$authority/"
}

private fun readSites(origins: List<String>): List<SiteCookies> = origins.map { origin ->
    val cookies = runCatching { CookieManager.getInstance().getCookie(origin) }
        .getOrNull()
        .orEmpty()
    SiteCookies(origin, Uri.parse(origin).host ?: origin, cookies)
}

private fun cookiePairs(raw: String): List<Pair<String, String>> = raw.split(';').mapNotNull { part ->
    val trimmed = part.trim()
    val index = trimmed.indexOf('=')
    if (index <= 0) null else trimmed.substring(0, index).trim() to trimmed.substring(index + 1)
}

/** Replace the site's cookies with [raw]; an empty value deletes them. */
private fun saveSiteCookies(url: String, raw: String) {
    val manager = CookieManager.getInstance()
    val before = cookiePairs(manager.getCookie(url).orEmpty()).map { it.first }.toSet()
    val after = cookiePairs(raw).toMap()
    for (name in before - after.keys) manager.setCookie(url, "$name=; Max-Age=0")
    for ((name, value) in after) manager.setCookie(url, "$name=$value")
    manager.flush()
}
