package io.furryr.file.ui.util

import android.content.Context
import io.furryr.file.R
import io.furryr.file.core.exception.ErrorPresentation
import io.furryr.file.core.exception.PresentableException

/**
 * The one place a failure becomes user text.
 *
 * A [PresentableException] carries its own wording: the provider or addon owns
 * the localization, so the shell never knows a protocol or error key.
 */
fun Context.errorText(error: Throwable?, fallbackRes: Int = R.string.toast_failed): String =
    when (error) {
        is PresentableException -> presentationText(error.presentation, fallbackRes)
        else -> error?.localizedMessage?.takeIf { it.isNotBlank() } ?: getString(fallbackRes)
    }

private fun Context.presentationText(
    presentation: ErrorPresentation,
    fallbackRes: Int,
): String = when (presentation) {
    is ErrorPresentation.ServiceUnavailable ->
        getString(R.string.service_not_started, presentation.endpoint)
    ErrorPresentation.PermissionDenied -> getString(R.string.permission_denied)
    is ErrorPresentation.Message ->
        presentation.text?.takeIf { it.isNotBlank() } ?: getString(fallbackRes)
    // A provider key without a shell mapping stays a generic failure.
    is ErrorPresentation.Keyed -> getString(fallbackRes)
}
