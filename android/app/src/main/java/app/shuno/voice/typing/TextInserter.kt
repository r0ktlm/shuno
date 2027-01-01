package app.shuno.voice.typing

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo

data class InsertionPlan(
    val mergedText: String,
    val insertedChunk: String,
    val newCursorPos: Int,
)

sealed class InsertResult {
    data class Inserted(val insertedText: String, val method: String) : InsertResult()
    data object CopiedToClipboard : InsertResult()
    data object BlockedPassword : InsertResult()
    data object SwitchedAppCopied : InsertResult()
}

object TextInserter {

    /**
     * Pure text-building helper (unit-tested on JVM).
     * - Treats hint text as empty.
     * - Adds a leading space if the character immediately before the cursor is not whitespace/newline.
     */
    fun buildInsertionText(
        existingText: String?,
        selStart: Int,
        selEnd: Int,
        newText: String,
        isHint: Boolean,
    ): InsertionPlan {
        val cleanNew = newText.trim()
        val base = if (isHint || existingText == null) "" else existingText
        val start = if (selStart < 0 || selStart > base.length) base.length else selStart
        val end = if (selEnd < start || selEnd > base.length) start else selEnd

        val before = base.substring(0, start)
        val after = base.substring(end)

        val needsSpace = before.isNotEmpty() && !before.last().isWhitespace()
        val chunk = if (needsSpace) " $cleanNew" else cleanNew
        val merged = before + chunk + after
        return InsertionPlan(
            mergedText = merged,
            insertedChunk = chunk,
            newCursorPos = before.length + chunk.length,
        )
    }

    /**
     * Builds the text after undoing the last insertion, ONLY if the text immediately
     * before the cursor matches `insertedChunk` exactly (Section 9.6).
     */
    fun buildUndoText(
        existingText: String?,
        cursorPos: Int,
        insertedChunk: String,
    ): Pair<String, Int>? {
        if (existingText.isNullOrEmpty() || insertedChunk.isEmpty()) return null
        val pos = if (cursorPos < 0 || cursorPos > existingText.length) existingText.length else cursorPos
        if (pos < insertedChunk.length) return null
        val slice = existingText.substring(pos - insertedChunk.length, pos)
        if (slice != insertedChunk) return null
        val newText = existingText.substring(0, pos - insertedChunk.length) + existingText.substring(pos)
        return newText to (pos - insertedChunk.length)
    }

    /**
     * Inserts `text` into the currently focused editable field using at most ONE successful method:
     * 1. Android 13+: Accessibility InputMethod currentInputConnection.commitText
     * 2. Focused editable AccessibilityNodeInfo ACTION_SET_TEXT + ACTION_SET_SELECTION
     * 3. Clipboard + ACTION_PASTE
     * 4. Leave on clipboard and return CopiedToClipboard
     */
    fun insert(
        context: Context,
        service: ShunoAccessibilityService?,
        text: String,
        expectedPackage: String?,
    ): InsertResult {
        val clean = text.trim()
        if (clean.isEmpty()) return InsertResult.CopiedToClipboard

        if (service == null) {
            copyToClipboard(context, clean)
            return InsertResult.CopiedToClipboard
        }

        // Never type into a different app if user switched away while finalizing
        val currentPkg = service.currentActivePackage()
        if (expectedPackage != null && currentPkg != null && currentPkg != expectedPackage) {
            copyToClipboard(context, clean)
            return InsertResult.SwitchedAppCopied
        }

        val focused = service.findFocusedEditableNode()
        if (focused != null && focused.isPassword) {
            return InsertResult.BlockedPassword
        }

        // Compute leading-space awareness from focused node if available
        val existing = focused?.text?.toString()
        val isHint = focused != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && focused.isShowingHintText
        val selStart = focused?.textSelectionStart ?: -1
        val selEnd = focused?.textSelectionEnd ?: -1
        val plan = buildInsertionText(existing, selStart, selEnd, clean, isHint)

        // Method 1: Android 13+ Accessibility InputMethod commitText
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            try {
                val ic = service.inputMethod?.currentInputConnection
                if (ic != null) {
                    ic.commitText(plan.insertedChunk, 1, null)
                    return InsertResult.Inserted(plan.insertedChunk, "input_connection")
                }
            } catch (_: Throwable) {
                // Fall through to method 2
            }
        }

        // Method 2: ACTION_SET_TEXT + ACTION_SET_SELECTION on focused editable node
        if (focused != null && focused.isEditable) {
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, plan.mergedText)
            }
            if (focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
                val selArgs = Bundle().apply {
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, plan.newCursorPos)
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, plan.newCursorPos)
                }
                focused.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selArgs)
                return InsertResult.Inserted(plan.insertedChunk, "set_text")
            }

            // Method 3: Clipboard + ACTION_PASTE
            copyToClipboard(context, plan.insertedChunk)
            if (focused.performAction(AccessibilityNodeInfo.ACTION_PASTE)) {
                return InsertResult.Inserted(plan.insertedChunk, "paste")
            }
        }

        // Method 4: Leave on clipboard
        copyToClipboard(context, clean)
        return InsertResult.CopiedToClipboard
    }

    fun undoLastInsert(service: ShunoAccessibilityService?, insertedChunk: String): Boolean {
        if (service == null || insertedChunk.isEmpty()) return false
        val focused = service.findFocusedEditableNode() ?: return false
        if (focused.isPassword || !focused.isEditable) return false

        val existing = focused.text?.toString()
        val cursor = focused.textSelectionEnd
        val undone = buildUndoText(existing, cursor, insertedChunk) ?: return false

        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, undone.first)
        }
        if (focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
            val selArgs = Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, undone.second)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, undone.second)
            }
            focused.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selArgs)
            return true
        }
        return false
    }

    fun copyToClipboard(context: Context, text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("Shuno", text))
    }
}
