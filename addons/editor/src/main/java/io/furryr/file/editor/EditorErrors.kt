package io.furryr.file.editor

import java.nio.charset.CharacterCodingException

/** File-format failures belong to the editor, not to a storage provider. */
fun editorErrorText(error: Throwable?): String = when (error) {
    is CharacterCodingException -> EditorText.get("editor_invalid_encoding")
    else -> error?.localizedMessage?.takeIf { it.isNotBlank() } ?: EditorText.get("toast_failed")
}
