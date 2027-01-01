package app.shuno.voice

import app.shuno.voice.bubble.BubblePositioner
import app.shuno.voice.bubble.IntBox
import app.shuno.voice.typing.TextInserter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Step6And7UnitTest {

    private val safe = IntBox(0, 80, 1080, 2300)

    @Test
    fun bubbleAtBottomMovesAboveKeyboardAndNeverMutatesUserPos() {
        val userPos = IntBox(920, 1800, 1060, 1940)
        val ime = IntBox(0, 1450, 1080, 2300)
        val pos = BubblePositioner.targetPosition(userPos = userPos, ime = ime, safe = safe, marginPx = 30)
        assertTrue("Expected bubble above keyboard", pos.y + userPos.height <= ime.top - 30)
        // When keyboard closes, returns to original userPos
        val restored = BubblePositioner.targetPosition(userPos = userPos, ime = null, safe = safe, marginPx = 30)
        assertEquals(userPos.top, restored.y)
    }

    @Test
    fun bubbleAtTopDoesNotMoveWhenKeyboardOpens() {
        val userPos = IntBox(920, 300, 1060, 440)
        val ime = IntBox(0, 1450, 1080, 2300)
        val pos = BubblePositioner.targetPosition(userPos = userPos, ime = ime, safe = safe, marginPx = 30)
        assertEquals(300, pos.y)
    }

    @Test
    fun fallbackModeClampsToTop55Percent() {
        val userPos = IntBox(920, 1900, 1060, 2040)
        val pos = BubblePositioner.targetPosition(
            userPos = userPos,
            ime = null,
            safe = safe,
            marginPx = 30,
            fallbackTop55Only = true,
        )
        val maxBottom = safe.top + (safe.height * 0.55f).toInt()
        assertTrue(pos.y + userPos.height <= maxBottom)
    }

    @Test
    fun textInserterAddsSpaceTreatsHintAsEmptyAndSupportsExactUndo() {
        val emptyHint = TextInserter.buildInsertionText("Message", 0, 0, "হ্যালো", isHint = true)
        assertEquals("হ্যালো", emptyHint.mergedText)
        assertEquals(6, emptyHint.newCursorPos)

        val append = TextInserter.buildInsertionText("হ্যালো", 6, 6, "বন্ধু", isHint = false)
        assertEquals("হ্যালো বন্ধু", append.mergedText)
        assertEquals(" বন্ধু", append.insertedChunk)

        val undone = TextInserter.buildUndoText(append.mergedText, append.newCursorPos, append.insertedChunk)
        assertEquals("হ্যালো" to 6, undone)

        // Undo must refuse if user edited text after insertion
        val edited = "হ্যালো বন্ধু!"
        assertNull(TextInserter.buildUndoText(edited, edited.length, append.insertedChunk))
    }
}
