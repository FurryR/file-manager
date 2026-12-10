package io.furryr.file.editor

import io.github.rosemoe.sora.text.CharPosition
import io.github.rosemoe.sora.text.Content
import io.github.rosemoe.sora.text.ContentLine
import io.github.rosemoe.sora.text.ContentListener
import io.github.rosemoe.sora.text.Cursor
import io.github.rosemoe.sora.text.Indexer
import io.github.rosemoe.sora.text.LineSeparator
import io.github.rosemoe.sora.text.TextRange
import io.github.rosemoe.sora.text.bidi.Directions
import io.github.rosemoe.sora.util.IntPair

/**
 * Read-only Sora buffer over an indexed [PagedTextDocument]; lines are read on demand.
 * The document is attached after construction because the [Content] constructor calls
 * back into the buffer.
 */
internal class PagedContent : Content() {
    private var document: PagedTextDocument? = null
    private val lines = object : LinkedHashMap<Int, String>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, String>?): Boolean = size > 256
    }
    private val indexer = DocumentIndexer()
    private val cursorValue by lazy { Cursor(this) }

    fun attach(document: PagedTextDocument) {
        this.document = document
    }

    private fun lineText(line: Int): String = synchronized(lines) {
        lines.getOrPut(line) { document?.lineText(line).orEmpty() }
    }

    override fun getLineCount(): Int = document?.lineCount() ?: 0

    override fun getColumnCount(line: Int): Int = document?.columnCount(line) ?: 0

    override fun getColumnCountUnsafe(line: Int): Int = document?.columnCount(line) ?: 0

    override fun getLine(line: Int): ContentLine = ContentLine(lineText(line)).apply {
        setLineSeparator(getLineSeparatorUnsafe(line))
    }

    override fun getLineString(line: Int): String = lineText(line)

    override fun getLineSeparatorUnsafe(line: Int): LineSeparator {
        val count = document?.lineCount() ?: 0
        return if (line < count - 1) LineSeparator.LF else LineSeparator.NONE
    }

    override val length: Int get() = document?.totalLength() ?: 0

    override fun get(index: Int): Char = document?.charAt(index) ?: '\u0000'

    override fun subSequence(start: Int, end: Int): CharSequence = substring(start, end)

    override fun substring(start: Int, end: Int): String = document?.substring(start, end).orEmpty()

    override fun getCharIndex(line: Int, column: Int): Int = document?.charIndex(line, column) ?: 0

    override fun getIndexer(): Indexer = indexer

    override fun getCursor(): Cursor = cursorValue

    override fun isCursorCreated(): Boolean = true

    override fun isValidPosition(position: CharPosition?): Boolean {
        val document = document ?: return false
        if (position == null) return false
        return position.line in 0 until document.lineCount() &&
            position.column in 0..document.columnCount(position.line)
    }

    override fun checkIndex(index: Int) {
        if (index < 0 || index > length) {
            throw IndexOutOfBoundsException("Index $index out of bounds for length $length")
        }
    }

    override fun checkLine(line: Int) {
        if (line < 0 || line >= getLineCount()) {
            throw IndexOutOfBoundsException("Line $line out of bounds for ${getLineCount()} lines")
        }
    }

    override fun checkLineAndColumn(line: Int, column: Int) {
        checkLine(line)
        val columns = getColumnCount(line)
        if (column < 0 || column > columns) {
            throw IndexOutOfBoundsException("Column $column out of bounds for line $line length $columns")
        }
    }

    override fun getLineDirections(line: Int): Directions =
        Directions(longArrayOf(IntPair.pack(0, 0)), document?.columnCount(line) ?: 0)

    override fun isRtlAt(line: Int, column: Int): Boolean = false

    override fun setBidiEnabled(enabled: Boolean) = Unit

    override fun isBidiEnabled(): Boolean = false

    override fun addContentListener(listener: ContentListener) = Unit

    override fun removeContentListener(listener: ContentListener) = Unit

    override fun beginBatchEdit(): Boolean = false

    override fun endBatchEdit(): Boolean = false

    override fun resetBatchEdit() = Unit

    override fun isInBatchEdit(): Boolean = false

    override fun getNestedBatchEdit(): Int = 0

    override fun setUndoEnabled(enabled: Boolean) = Unit

    override fun isUndoManagerWorking(): Boolean = false

    override fun canUndo(): Boolean = false

    override fun canRedo(): Boolean = false

    override fun undo(): TextRange? = null

    override fun redo() = Unit

    override fun runReadActionsOnLines(
        startLine: Int,
        endLine: Int,
        consumer: Content.ContentLineConsumer,
    ) {
        for (line in startLine..endLine) consumer.accept(line, getLine(line), getLineDirections(line))
    }

    override fun runReadActionsOnLines(
        startLine: Int,
        endLine: Int,
        consumer: Content.ContentLineConsumer2,
    ) {
        val flag = Content.ContentLineConsumer2.AbortFlag()
        for (line in startLine..endLine) {
            if (flag.set) return
            consumer.accept(line, getLine(line), flag)
        }
    }

    private inner class DocumentIndexer : Indexer {
        override fun getCharIndex(line: Int, column: Int): Int =
            document?.charIndex(line, column) ?: 0

        override fun getCharLine(index: Int): Int =
            document?.charPosition(index)?.first ?: 0

        override fun getCharColumn(index: Int): Int =
            document?.charPosition(index)?.second ?: 0

        override fun getCharPosition(index: Int): CharPosition {
            val (line, column) = document?.charPosition(index) ?: (0 to 0)
            return CharPosition(line, column, index)
        }

        override fun getCharPosition(line: Int, column: Int): CharPosition =
            CharPosition(line, column, document?.charIndex(line, column) ?: 0)

        override fun getCharPosition(index: Int, position: CharPosition) {
            val (line, column) = document?.charPosition(index) ?: (0 to 0)
            position.index = index
            position.line = line
            position.column = column
        }

        override fun getCharPosition(line: Int, column: Int, position: CharPosition) {
            position.index = document?.charIndex(line, column) ?: 0
            position.line = line
            position.column = column
        }
    }
}
