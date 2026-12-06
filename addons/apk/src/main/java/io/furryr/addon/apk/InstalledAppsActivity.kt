package io.furryr.addon.apk

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import io.furryr.file.addon.AddonActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.furryr.addon.apk.api.ApkText
import io.furryr.addon.apk.api.apkText
import io.furryr.addon.apk.api.ApkAction
import io.furryr.addon.apk.api.ApkDetails
import io.furryr.addon.apk.api.ApkDialog
import io.furryr.addon.apk.api.loadApkDetails
import io.furryr.addon.apk.api.ApkIcons
import io.furryr.file.addon.api.AddonThemed
import io.furryr.file.addon.api.HostPicker
import io.furryr.addon.apk.api.formatSize
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

class InstalledAppsActivity : AddonActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        // The stub component lives in the host package; the addon package is not
        // the one the picker activity is declared in.
        val hostPackage = intent?.component?.packageName ?: packageName
        setContent {
            AddonThemed(darkTheme = prefs.getBoolean("dark_theme", true)) {
                Surface(Modifier.fillMaxSize()) { InstalledAppsPage(hostPackage) { finish() } }
            }
        }
    }
}

private enum class AppSort(val labelKey: String) {
    Name("name_label"), Package("apk_package_name"), Size("apk_size"),
    FirstInstall("apk_first_install"), LastUpdate("apk_last_update"),
}

/** Rows published per parsed batch; small enough to stream, large enough to avoid churn. */
private const val BatchSize = 16

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun InstalledAppsPage(hostPackage: String, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var apps by remember { mutableStateOf(emptyList<ApkDetails>()) }
    var generation by remember { mutableIntStateOf(-1) }
    var system by rememberSaveable { mutableStateOf(false) }
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var sort by rememberSaveable { mutableStateOf(AppSort.Name) }
    var sortMenu by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<ApkDetails?>(null) }
    var loading by remember { mutableStateOf(true) }
    var exporting by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    // The pending export must survive the picker round trip, which can recreate
    // the activity. Only the package name is saveable; the archive type and
    // details are re-read from the package manager when the destination comes
    // back.
    var pendingPackage by rememberSaveable { mutableStateOf<String?>(null) }
    val searchFocus = remember { FocusRequester() }
    LaunchedEffect(searching) {
        if (searching) searchFocus.requestFocus()
    }

    LifecycleResumeEffect(Unit) {
        generation++
        onPauseOrDispose { }
    }

    // Installing or removing an app while this screen is open must update the
    // list; the resume effect only covers returning from another screen.
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(receiverContext: Context?, intent: Intent?) {
                generation++
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        onDispose { context.unregisterReceiver(receiver) }
    }

    LaunchedEffect(generation) {
        if (generation < 0) return@LaunchedEffect
        loading = true
        error = null
        apps = emptyList()
        try {
            withContext(Dispatchers.IO) {
                @Suppress("DEPRECATION")
                val packages = context.packageManager.getInstalledPackages(0)
                // Publish in small batches so rows appear while later packages
                // are still being parsed instead of after the whole list.
                val batch = ArrayList<ApkDetails>(BatchSize)
                for ((index, info) in packages.withIndex()) {
                    currentCoroutineContext().ensureActive()
                    val app = info.applicationInfo
                    if (app != null) {
                        val details = try {
                            loadApkDetails(context, File(app.sourceDir), info)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            null
                        }
                        if (details != null) batch += details
                    }
                    if (batch.size >= BatchSize || index == packages.lastIndex) {
                        if (batch.isNotEmpty()) {
                            val publish = ArrayList(batch)
                            batch.clear()
                            withContext(Dispatchers.Main.immediate) { apps = apps + publish }
                        }
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            error = failure.message ?: failure.toString()
        } finally { loading = false }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val packageName = pendingPackage
        pendingPackage = null
        val uri = result.data?.data?.takeIf { result.resultCode == android.app.Activity.RESULT_OK }
        if (packageName != null && uri != null) {
            exporting = true
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        val details = context.packageManager.getPackageInfo(packageName, 0).let { info ->
                            loadApkDetails(context, File(requireNotNull(info.applicationInfo).sourceDir), info)
                        }
                        context.contentResolver.openOutputStream(uri, "wt")?.use { output ->
                            ApkExport.write(details, ApkExport.format(details.info), output)
                        } ?: error("Cannot write package")
                    }
                    Toast.makeText(context, ApkText.get("apk_exported"), Toast.LENGTH_SHORT).show()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    error = failure.message ?: failure.toString()
                } finally { exporting = false }
            }
        }
    }

    /**
     * Start an export. The package decides the archive type (a base-only package
     * is a plain `.apk`, one with splits is an `.apks`), so the picker is
     * launched with that extension and MIME already filled in.
     */
    fun startExport(apk: ApkDetails) {
        val format = ApkExport.format(apk.info)
        pendingPackage = apk.info.packageName
        picker.launch(HostPicker.intent(hostPackage, Intent.ACTION_CREATE_DOCUMENT).apply {
            type = format.mime
            addCategory(Intent.CATEGORY_OPENABLE)
            putExtra(Intent.EXTRA_TITLE, "${ApkExport.baseName(apk.info)}.${format.extension}")
        })
    }

    val visible by produceState(emptyList<ApkDetails>(), apps, system, query, sort) {
        value = withContext(Dispatchers.Default) {
            val filtered = apps.filter { apk ->
                val flags = apk.info.applicationInfo?.flags ?: 0
                val isSystem = flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
                isSystem == system && (apk.label.contains(query, true) || apk.info.packageName.contains(query, true))
            }
            when (sort) {
                AppSort.Name -> filtered.sortedBy { it.label.lowercase(Locale.ROOT) }
                AppSort.Package -> filtered.sortedBy { it.info.packageName.lowercase(Locale.ROOT) }
                AppSort.Size -> filtered.sortedByDescending { it.size }
                AppSort.FirstInstall -> filtered.sortedByDescending { it.info.firstInstallTime }
                AppSort.LastUpdate -> filtered.sortedByDescending { it.info.lastUpdateTime }
            }
        }
    }

    fun navigate(path: String) {
        selected = null
        io.furryr.file.addon.api.HostPages.open(context, path, newTab = true)
    }

    Scaffold(topBar = {
        TopAppBar(
            title = {
                if (searching) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.titleMedium,
                        placeholder = { Text(apkText("installed_apps_search")) },
                        modifier = Modifier.fillMaxWidth().focusRequester(searchFocus),
                    )
                } else {
                    Column {
                        Text(apkText("installed_apps"))
                        if (visible.isNotEmpty()) {
                            Text(
                                apkText("installed_apps_count", visible.size),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            },
            navigationIcon = { IconButton(onClick = onBack) { Icon(ApkIcons.AutoMirrored.Filled.ArrowBack, null) } },
            actions = {
                IconButton(onClick = { searching = !searching; if (!searching) query = "" }) {
                    Icon(
                        if (searching) ApkIcons.Close else ApkIcons.Search,
                        apkText("installed_apps_search"),
                    )
                }
                if (!searching) {
                    Box {
                        IconButton(onClick = { sortMenu = true }) {
                            Icon(ApkIcons.Sort, apkText("installed_apps_sort"))
                        }
                        DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                            AppSort.entries.forEach { choice ->
                                DropdownMenuItem(text = { Text(apkText(choice.labelKey)) }, onClick = { sort = choice; sortMenu = false })
                            }
                        }
                    }
                }
            },
        )
    }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            TabRow(selectedTabIndex = if (system) 1 else 0) {
                Tab(
                    selected = !system,
                    onClick = { system = false },
                    text = { Text(apkText("installed_apps_user")) },
                )
                Tab(
                    selected = system,
                    onClick = { system = true },
                    text = { Text(apkText("installed_apps_system")) },
                )
            }
            if (loading || exporting) LinearProgressIndicator(Modifier.fillMaxWidth())
            LazyColumn(Modifier.weight(1f)) {
                items(visible, key = { it.info.packageName }) { apk ->
                    Row(
                        Modifier.fillMaxWidth().clickable(enabled = !exporting) { selected = apk }.padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        val icon = apk.icon
                        if (icon != null) {
                            Image(icon, null, Modifier.size(48.dp))
                        } else {
                            Icon(ApkIcons.Description, null, Modifier.size(48.dp))
                        }
                        Column(Modifier.weight(1f)) {
                            Text(apk.label, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${apk.info.versionName.orEmpty()}  ${formatSize(apk.size)}", style = MaterialTheme.typography.bodySmall,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(apk.info.packageName, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
    selected?.let { apk ->
        ApkDialog(apk, installedMode = true, onNavigate = ::navigate, onDismiss = { selected = null }, onAction = { action ->
            try {
                val packageUri = Uri.fromParts("package", apk.info.packageName, null)
                when (action) {
                    ApkAction.Launch -> {
                        val intent = context.packageManager.getLaunchIntentForPackage(apk.info.packageName)
                            ?: error(ApkText.get("apk_cannot_launch"))
                        context.startActivity(intent)
                    }
                    ApkAction.Details -> context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri))
                    ApkAction.Uninstall -> {
                        @Suppress("DEPRECATION")
                        val intent = Intent(Intent.ACTION_UNINSTALL_PACKAGE, packageUri)
                        context.startActivity(intent)
                    }
                    ApkAction.Export -> startExport(apk)
                    else -> Unit
                }
                selected = null
            } catch (failure: Exception) {
                error = failure.message ?: failure.toString()
            }
        })
    }
    error?.let { message ->
        AlertDialog(onDismissRequest = { error = null }, title = { Text(apkText("warning")) },
            text = { Text(message) }, confirmButton = { TextButton(onClick = { error = null }) { Text(apkText("ok")) } })
    }
}
