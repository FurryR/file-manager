package io.furryr.file.editor

import android.content.Context
import io.github.rosemoe.sora.widget.CodeEditor

/** Sora editor that can rebuild its layout after the paged content grows. */
internal class StreamingCodeEditor(context: Context) : CodeEditor(context) {
    fun rebuildLayout() {
        createLayout()
        requestLayout()
        invalidate()
    }
}
