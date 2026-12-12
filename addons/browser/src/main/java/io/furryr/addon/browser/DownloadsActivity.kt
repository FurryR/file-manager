package io.furryr.addon.browser

import android.content.Context
import android.os.Bundle
import io.furryr.addon.browser.http.BrowserTransfer
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.furryr.addon.browser.http.WebTransfers
import io.furryr.file.addon.AddonActivity

/**
 * HTTP(S) downloads owned by the browser addon.
 *
 * The list is the live [WebTransfers] surface: a range-backed handle reports
 * the bytes it fetched, a stream-only body reports a determinate total, and a
 * paused transfer stops asking the network for more blocks.
 */
class DownloadsActivity : AddonActivity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(BrowserLocale.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        setContent {
            BrowserTheme(darkTheme = prefs.getBoolean("dark_theme", true)) {
                DownloadsPage(onBack = { finish() })
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DownloadsPage(onBack: () -> Unit) {
    val transfers by WebTransfers.progress.collectAsState()
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.downloads_title)) },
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
                .padding(padding),
        ) {
            if (transfers.isEmpty()) {
                Text(
                    text = stringResource(R.string.downloads_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp),
                )
            } else {
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    items(transfers, key = { it.id }) { transfer ->
                        DownloadRow(transfer)
                        BrowserSettingsDivider()
                    }
                }
            }
        }
    }
}

@Composable
private fun DownloadRow(transfer: BrowserTransfer) {
    val determinate = !transfer.onDemand && transfer.totalBytes > 0L
    val progress = if (determinate) {
        (transfer.fetchedBytes.toFloat() / transfer.totalBytes.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Text(
            text = transfer.name,
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = transfer.url,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(6.dp))
        if (determinate) {
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(
                    R.string.downloads_progress,
                    formatBytes(transfer.fetchedBytes),
                    formatBytes(transfer.totalBytes),
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            if (transfer.reading > 0 && !transfer.paused) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(4.dp))
            }
            Text(
                text = stringResource(
                    R.string.downloads_downloaded,
                    formatBytes(transfer.fetchedBytes),
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (transfer.paused) {
            Text(
                text = stringResource(R.string.downloads_paused),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Spacer(Modifier.weight(1f))
            TextButton(
                onClick = {
                    if (transfer.paused) WebTransfers.resume(transfer.id)
                    else WebTransfers.pause(transfer.id)
                },
            ) {
                Text(
                    stringResource(
                        if (transfer.paused) R.string.downloads_resume else R.string.downloads_pause,
                    )
                )
            }
            TextButton(onClick = { WebTransfers.cancel(transfer.id) }) {
                Text(
                    text = stringResource(R.string.downloads_cancel),
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

private fun formatBytes(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val units = arrayOf("KiB", "MiB", "GiB", "TiB")
    var value = bytes.toDouble()
    var unit = -1
    while (value >= 1024.0 && unit < units.lastIndex) {
        value /= 1024.0
        unit++
    }
    return String.format(java.util.Locale.ROOT, "%.1f %s", value, units[unit])
}
