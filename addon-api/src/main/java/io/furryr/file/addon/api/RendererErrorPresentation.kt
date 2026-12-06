package io.furryr.file.addon.api

import androidx.compose.runtime.Composable
import io.furryr.file.core.exception.ErrorPresentation

/** An addon-owned message with an actionable page, using the shared error pipeline. */
abstract class RendererErrorPresentation(text: String) : ErrorPresentation.Message(text) {
    @Composable
    abstract fun Content(ctx: RendererContext, retry: () -> Unit)
}
