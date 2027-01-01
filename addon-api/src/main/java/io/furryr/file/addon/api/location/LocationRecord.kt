package io.furryr.file.addon.api.location

import androidx.compose.runtime.Composable

/**
 * One persisted location, opaque to the app.
 *
 * The app stores the row and copies it through backup/restore; [payload] is
 * written and read only by the provider named in [provider]. A provider that
 * needs a schema version puts it inside its own payload.
 */
data class LocationRecord(
    val id: String,
    val provider: String,
    val title: String,
    val sortOrder: Int,
    val payload: ByteArray,
) {
    override fun equals(other: Any?): Boolean =
        other is LocationRecord && id == other.id && provider == other.provider &&
            title == other.title && sortOrder == other.sortOrder &&
            payload.contentEquals(other.payload)

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + provider.hashCode()
        result = 31 * result + title.hashCode()
        result = 31 * result + sortOrder
        result = 31 * result + payload.contentHashCode()
        return result
    }
}

/** App-owned, provider-agnostic location storage. */
interface LocationStore {
    fun records(provider: String): List<LocationRecord>
    fun allRecords(): List<LocationRecord>
    fun record(provider: String, id: String): LocationRecord?
    fun save(record: LocationRecord): Result<Unit>
    fun delete(provider: String, id: String): Result<Unit>
    fun reorder(provider: String, ids: List<String>): Result<Unit>
}

/**
 * The provider's add wizard.
 *
 * The provider draws every protocol input itself through [Form]; the shell only
 * owns the shared address field and the dialog frame. Identity pickers, inline
 * identity creation, secret fields and their validation never enter the shell.
 *
 * The address and the form are one value seen from two sides: [fromAddress]
 * fills the fields when a typed address names this protocol, and [toAddress]
 * writes the fields back so the shared address field follows an edit. A wizard
 * that cannot express one of the two leaves it null and that direction is a
 * plain field edit.
 */
interface LocationWizard {
    val kind: String
    val provider: String
    val title: String

    /** One line under the protocol title describing what this wizard connects to. */
    val description: String

    /** Protocol header seeded into the address when this wizard is picked. */
    val addressPrefix: String

    /** Fill fields from one typed address (path or URL); null means "not mine". */
    fun fromAddress(address: String): Map<String, String?>? = null

    /** The address the current fields describe; null keeps the typed address. */
    fun toAddress(values: Map<String, String?>): String? = null

    /** Addon-drawn inputs. State lives in [values] so `commit` can read it. */
    @Composable
    fun Form(values: MutableMap<String, String?>)

    fun commit(values: Map<String, String?>): Result<Any>
}
