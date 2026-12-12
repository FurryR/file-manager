package io.furryr.file.ui.screens

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import io.furryr.file.ui.icons.Icons
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import io.furryr.file.AppLocale
import io.furryr.file.R
import io.furryr.file.ui.theme.FileManagerTheme

class LicensesActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocale.wrap(newBase))
    }

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        setContent {
            val darkTheme = remember { prefs.getBoolean("dark_theme", true) }
            var searching by rememberSaveable { mutableStateOf(false) }
            var query by rememberSaveable { mutableStateOf("") }
            val searchFocus = remember { FocusRequester() }
            LaunchedEffect(searching) {
                if (searching) searchFocus.requestFocus()
            }
            FileManagerTheme(darkTheme = darkTheme) {
                Scaffold(
                    topBar = {
                        TopAppBar(
                            title = {
                                if (searching) {
                                    OutlinedTextField(
                                        value = query,
                                        onValueChange = { query = it },
                                        singleLine = true,
                                        textStyle = MaterialTheme.typography.titleMedium,
                                        placeholder = { Text(stringResource(R.string.properties_search)) },
                                        modifier = Modifier.fillMaxWidth().focusRequester(searchFocus),
                                    )
                                } else {
                                    Text(stringResource(R.string.licenses_title))
                                }
                            },
                            navigationIcon = {
                                IconButton(onClick = { finish() }) {
                                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                                }
                            },
                            actions = {
                                IconButton(onClick = { searching = !searching; if (!searching) query = "" }) {
                                    Icon(
                                        if (searching) Icons.Default.Close else Icons.Default.Search,
                                        stringResource(
                                            if (searching) R.string.cd_close_search
                                            else R.string.properties_search,
                                        ),
                                    )
                                }
                            },
                        )
                    },
                ) { padding ->
                    LicensesScreen(query = query, modifier = Modifier.padding(padding))
                }
            }
        }
    }
}
