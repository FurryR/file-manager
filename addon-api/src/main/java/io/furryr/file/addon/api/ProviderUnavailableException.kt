package io.furryr.file.addon.api

import io.furryr.file.core.exception.ErrorPresentation
import io.furryr.file.core.exception.PresentableException

/**
 * A provider endpoint exists but cannot answer right now: its backing service
 * is not running, not reachable, or has not been started yet.
 *
 * [endpoint] is an opaque provider fact (for SAF it is the content authority),
 * never a UI action. A renderer decides whether the failure gets a retry or a
 * "start the target app" affordance.
 *
 * It lives in the addon API because a provider that is now a addon payload has
 * to throw it; the host keeps reading the same type through `:core`'s exception
 * contract.
 */
class ProviderUnavailableException(
    val endpoint: String,
    cause: Throwable? = null,
) : PresentableException("Provider unavailable: $endpoint", cause) {
    override val presentation: ErrorPresentation =
        ErrorPresentation.ServiceUnavailable(endpoint)
}
