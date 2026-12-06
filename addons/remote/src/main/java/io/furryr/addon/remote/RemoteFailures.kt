package io.furryr.addon.remote

import androidx.compose.runtime.Composable
import io.furryr.file.addon.api.RendererContext
import io.furryr.file.addon.api.RendererErrorPresentation
import io.furryr.file.core.exception.ErrorPresentation
import io.furryr.file.core.exception.PresentableException

/**
 * Remote failures carry their own localized text.
 *
 * The shell renders the message and never knows an SSH or AList error code:
 * wording, format and arguments all live in this addon's resources.
 */
internal enum class SshError(val stringKey: String) {
    KEY_UNLOCK("ssh_error_key_unlock"),
    CONNECT("ssh_error_connect"),
    CHANNEL("ssh_error_channel"),
    TIMEOUT("ssh_error_timeout"),
    COMMAND("ssh_error_command"),
    TRANSFER("ssh_error_transfer"),
    RESPONSE("ssh_error_response"),
    FILE_CHANGED("ssh_error_file_changed"),
    UNAVAILABLE("ssh_error_unavailable"),
    CANCELLED("ssh_error_cancelled"),
}

internal class SshException(
    val error: SshError,
    val detail: String? = null,
    cause: Throwable? = null,
) : PresentableException("SSH ${error.name}${detail?.let { ": $it" }.orEmpty()}", cause) {
    override val presentation: ErrorPresentation = ErrorPresentation.Message(
        when (error) {
            SshError.COMMAND -> RemoteStrings.text("ssh_error_command", detail.orEmpty())
            SshError.TRANSFER -> detail?.takeIf { it.isNotBlank() }
                ?.let { RemoteStrings.text("ssh_error_transfer_detail", it) }
                ?: RemoteStrings.text("ssh_error_transfer")
            else -> RemoteStrings.text(error.stringKey)
        },
    )
}

/** AList refused access because a directory password is missing or wrong. */
internal class AlistDirectoryPasswordRequired(
    val locationId: String,
    val directory: String,
) : PresentableException("AList directory password required: $directory") {
    override val presentation: ErrorPresentation =
        ErrorPresentation.Message(RemoteStrings.text("remote_directory_password_title"))
}

/** SSH host key must be accepted before the provider connects. */
internal class SshHostKeyApprovalRequired(
    val host: String,
    val port: Int,
    val fingerprint: String,
    val keyBase64: String,
) : PresentableException("SSH host key approval required: $fingerprint") {
    override val presentation: ErrorPresentation = object : RendererErrorPresentation(RemoteStrings.text("remote_host_required")) {
        @Composable
        override fun Content(ctx: RendererContext, retry: () -> Unit) {
            RemoteHostApproval.Content(ctx, this@SshHostKeyApprovalRequired, retry)
        }
    }
}

/** SSH host key changed since it was trusted; the connection stays blocked. */
internal class SshHostKeyChangedException(val fingerprint: String) :
    PresentableException("SSH host key changed: $fingerprint") {
    override val presentation: ErrorPresentation =
        ErrorPresentation.Message(RemoteStrings.text("remote_host_changed", fingerprint))
}
