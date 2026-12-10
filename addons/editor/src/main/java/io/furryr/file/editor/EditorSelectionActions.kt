package io.furryr.file.editor

import io.github.rosemoe.sora.event.HandleStateChangeEvent
import io.github.rosemoe.sora.widget.CodeEditor
import io.github.rosemoe.sora.widget.component.EditorTextActionWindow

/** Restore text actions after a selection-handle drag, even if the popup was already hidden. */
internal class EditorSelectionActions(private val editor: CodeEditor) : EditorTextActionWindow(editor) {
    override fun onHandleStateChange(event: HandleStateChangeEvent) {
        super.onHandleStateChange(event)
        if (event.isHeld || event.handleType == HandleStateChangeEvent.HANDLE_TYPE_INSERT) return

        // Sora dispatches release BEFORE clearing hasAnyHeldHandle(). Wait for that transition
        // and the final handle layout, not a fixed delay or the popup's previous visibility.
        editor.postInLifecycle {
            if (isEnabled && !editor.isReleased && editor.isAttachedToWindow &&
                editor.cursor.isSelected && !editor.eventHandler.hasAnyHeldHandle()) {
                displayWindow()
            }
        }
    }
}
