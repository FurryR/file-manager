package io.furryr.addon.local

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.furryr.file.addon.api.FolderIcons
import io.furryr.file.addon.api.RendererErrorPresentation
import io.furryr.file.addon.api.RendererContext
import io.furryr.file.core.exception.ErrorPresentation
import io.furryr.file.core.exception.PresentableException

internal fun String.isAtOrBelow(root: String): Boolean =
    startsWith(root) && (length == root.length || this[root.length] == '/')

internal fun hasStorageReadAccess(context: Context): Boolean =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        Environment.isExternalStorageManager()
    } else {
        context.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) ==
            PackageManager.PERMISSION_GRANTED
    }

internal class StorageAccessException(
    private val text: (String) -> String,
    cause: Throwable? = null,
) : PresentableException(text("storage_access_title"), cause) {
    override val presentation: ErrorPresentation = object : RendererErrorPresentation(text("storage_access_title")) {
        @Composable
        override fun Content(ctx: RendererContext, retry: () -> Unit) {
            StorageAccessState(this@StorageAccessException.text, retry)
        }
    }
}

private val storagePermissions = arrayOf(
    Manifest.permission.READ_EXTERNAL_STORAGE,
    Manifest.permission.WRITE_EXTERNAL_STORAGE,
)
private const val STORAGE_REQUESTED = "storage_permissions_requested"

@Composable
private fun StorageAccessState(text: (String) -> String, retry: () -> Unit) {
    val context = LocalContext.current
    val preferences = remember(context) {
        context.getSharedPreferences("local_storage_access", Context.MODE_PRIVATE)
    }
    val settings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        // Settings does not return a grant result. Re-read this location, even after cancellation.
        retry()
    }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (hasStorageReadAccess(context)) {
            retry()
        } else if (context.storageActivity()
                ?.shouldShowRequestPermissionRationale(Manifest.permission.READ_EXTERNAL_STORAGE) == false
        ) {
            // Also handles a permanent denial made before this recovery UI was installed.
            val appPage = Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:${context.packageName}"),
            )
            if (!settings.launchStorageSettings(appPage)) {
                Toast.makeText(context, text("storage_access_settings_failed"), Toast.LENGTH_LONG).show()
            }
        }
    }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier.fillMaxSize().padding(24.dp),
    ) {
        Icon(
            imageVector = FolderIcons.Folder,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(72.dp),
        )
        Spacer(Modifier.height(12.dp))
        Text(
            text = text("storage_access_title"),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = text("storage_access_hint"),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(16.dp))
        Button(onClick = {
            if (hasStorageReadAccess(context)) {
                retry()
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val appPage = Intent(
                    Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:${context.packageName}"),
                )
                if (!settings.launchStorageSettings(appPage) &&
                    !settings.launchStorageSettings(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                ) {
                    Toast.makeText(context, text("storage_access_settings_failed"), Toast.LENGTH_LONG).show()
                }
            } else {
                val activity = context.storageActivity()
                val permanentlyDenied = preferences.getBoolean(STORAGE_REQUESTED, false) &&
                    activity?.shouldShowRequestPermissionRationale(Manifest.permission.READ_EXTERNAL_STORAGE) == false
                if (permanentlyDenied || activity == null) {
                    val appPage = Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:${context.packageName}"),
                    )
                    if (!settings.launchStorageSettings(appPage)) {
                        Toast.makeText(context, text("storage_access_settings_failed"), Toast.LENGTH_LONG).show()
                    }
                } else {
                    preferences.edit().putBoolean(STORAGE_REQUESTED, true).apply()
                    permissions.launch(storagePermissions)
                }
            }
        }) {
            Text(text("storage_access_authorize"))
        }
    }
}

private tailrec fun Context.storageActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.storageActivity()
    else -> null
}

private fun ActivityResultLauncher<Intent>.launchStorageSettings(intent: Intent): Boolean = try {
    launch(intent)
    true
} catch (_: ActivityNotFoundException) {
    false
} catch (_: SecurityException) {
    false
}
