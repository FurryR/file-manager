package io.furryr.file.editor

/** The editor's share of the host error wording: the addon owns no provider. */
fun editorErrorText(error: Throwable?): String =
    error?.localizedMessage?.takeIf { it.isNotBlank() } ?: EditorText.get("toast_failed")
