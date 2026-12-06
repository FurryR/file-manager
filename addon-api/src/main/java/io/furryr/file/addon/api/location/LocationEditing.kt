package io.furryr.file.addon.api.location

import androidx.compose.runtime.Composable

/**
 * A provider whose rows have editable fields.
 *
 * The shell asks for the form by row id and hands the values back; everything
 * protocol-specific (host, identity, secret, token) stays inside the provider.
 * A provider that has nothing to edit simply does not implement this.
 */
interface LocationEditing {
    /** Edit form and its starting values, or null when this row has none. */
    suspend fun editForm(locationId: String): LocationEdit?

    /** Apply the edited values to the row; failure text is shown by the shell. */
    suspend fun saveEdit(locationId: String, values: Map<String, String?>): Result<Unit>
}

/** One provider-drawn edit form plus its initial values. */
data class LocationEdit(
    val form: LocationForm,
    val values: Map<String, String?>,
)

/** The fields one provider draws; keys are its own. */
interface LocationForm {
    val title: String
    val description: String

    @Composable
    fun Form(values: MutableMap<String, String?>)
}
