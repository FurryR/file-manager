package io.furryr.addon.remote

import android.content.Context
import io.furryr.file.addon.Action
import io.furryr.file.addon.ActionContext
import io.furryr.file.addon.ActionState
import io.furryr.file.addon.Addon
import io.furryr.file.addon.App
import io.furryr.file.addon.DescribedAction
import io.furryr.file.addon.api.FileIconBinding
import io.furryr.file.addon.api.FileIconTint
import io.furryr.file.addon.api.FolderIcons
import io.furryr.file.addon.api.location.LocationStore
import io.furryr.file.core.FileProvider
import io.furryr.addon.remote.api.RemoteLocation
import io.furryr.addon.remote.api.RemoteProviderApi
import io.furryr.addon.remote.api.RemoteSchemes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Remote file providers: FTP and SFTP over the app's server records, AList and
 * SSH over the encrypted connection records.
 *
 * Credentials and trusted SSH host keys live in this addon's encrypted store;
 * the app only persists opaque location payloads and lists the wizard rows.
 */
class RemoteAddon : Addon {
    override fun register(app: App) {
        val store = app.require(LocationStore::class.java)
        val worldProviders = mutableListOf<FileProvider>()
        app.onClose {
            withContext(Dispatchers.IO) {
                for (provider in worldProviders) provider.disconnect()
                worldProviders.clear()
                SshControls.closeAll()
                SshWorkers.closeAll()
                SshConnections.disconnectAll()
            }
        }
        RemoteStrings.install { key, args -> app.text(key, *args) }
        for (scheme in listOf("ftp", "sftp", RemoteSchemes.SSH, RemoteSchemes.ALIST)) {
            app.fileIcon(
                FileIconBinding(
                    directory = true,
                    scheme = scheme,
                    icon = FolderIcons.Cloud,
                    tint = FileIconTint.Primary,
                ),
            )
        }
        RemoteSecrets.configure(app.context, store)
        app.clearData {
            val providers = setOf("ftp", "sftp", RemoteSchemes.SSH, RemoteSchemes.ALIST)
            for (record in store.allRecords()) {
                if (record.provider in providers) {
                    store.delete(record.provider, record.id)
                    RemoteProviders.forget(record.id)
                }
            }
            AlistDirectoryPasswords.clear()
            java.io.File(app.context.noBackupFilesDir, "remote-secrets.enc").delete()
            RemoteSecrets.configure(app.context, store)
        }
        app.export(RemoteProviderApi::class.java, Api(app, store))
        SshTerminals.configure(store)
        app.category("remote", { app.text("settings_remote") }, priority = 300)
        app.drawerSection("network", { app.text("drawer_group_network") }, order = 20)
        app.settingsAction(
            "remote",
            SettingsAction(app, "remote.identities", "ssh_keys", SshKeysActivity::class.java) {
                app.text("ssh_keys_desc")
            },
            priority = 200,
        )
        app.settingsAction(
            "remote",
            SettingsAction(app, "remote.trusted-hosts", "ssh_trusted_hosts", SshTrustedHostsActivity::class.java) {
                app.text("ssh_trusted_hosts_desc")
            },
            priority = 100,
        )
        app.world { files ->
            val cacheDir = app.context.cacheDir
            val providers = listOf(
                FtpProvider(store, cacheDir),
                SftpProvider(store, cacheDir),
            ) + RemoteProviders.providers(cacheDir, store)
            worldProviders += providers
            for (provider in providers) {
                for (scheme in provider.schemes) files.vfs.register(scheme, provider)
            }
        }
    }

    private class SettingsAction(
        private val app: App,
        override val id: String,
        private val labelKey: String,
        private val activity: Class<*>,
        private val summary: () -> String,
    ) : Action, DescribedAction {
        override val label: String get() = app.text(labelKey)
        override val description: String get() = summary()

        override fun state(context: ActionContext): ActionState = ActionState()

        override suspend fun invoke(context: ActionContext): Result<Unit> =
            app.startActivity(context.context, activity)
    }

    private class Api(
        private val app: App,
        private val store: LocationStore,
    ) : RemoteProviderApi {
        override fun providers(): List<FileProvider> =
            RemoteProviders.providers(app.context.cacheDir, store)

        override suspend fun verify(location: RemoteLocation): Result<Unit> =
            RemoteProviders.verify(location)

        override fun forget(id: String) = RemoteProviders.forget(id)

        override fun putDirectoryPassword(locationId: String, directory: String, password: String) =
            AlistDirectoryPasswords.put(locationId, directory, password)
    }
}
