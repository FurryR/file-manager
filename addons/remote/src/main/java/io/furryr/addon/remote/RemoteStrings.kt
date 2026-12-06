package io.furryr.addon.remote

/**
 * Addon localization for the parts that have no Context: providers, wizards,
 * failures and host-key approval. The addon registers its own resource lookup.
 */
internal object RemoteStrings {
    @Volatile
    private var lookup: ((String, Array<out Any>) -> String)? = null

    fun install(text: (String, Array<out Any>) -> String) {
        lookup = text
    }

    fun text(key: String, vararg args: Any): String = lookup?.invoke(key, args) ?: key
}
