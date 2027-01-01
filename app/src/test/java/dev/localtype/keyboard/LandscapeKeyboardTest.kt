package dev.localtype.keyboard

import android.text.InputType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test

class LandscapeKeyboardTest {
    @Test
    fun `language and symbol rows keep every key and have a spacebar on both sides`() {
        val modes = KeyboardLayout.Mode.entries.filter { it.supportsSplit }
        for (language in LanguageProfile.ALL) for (mode in modes) {
            val layout = KeyboardLayout.build(mode, showSwitchKey = true, numberRow = true, language = language,
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI, voiceKey = true)
            for (row in layout.rows) {
                val split = SplitKeyRow.from(row)
                val label = "${language.code} $mode: ${row.map { it.label }}"
                assertTrue(label, split.leftUnits > 0f && split.rightUnits > 0f)
                assertEquals(label, row.filterNot { it.action == KeyAction.Space },
                    split.keys.filterNot { it.action == KeyAction.Space })
                if (row.any { it.action == KeyAction.Space }) {
                    val left = split.keys[split.splitAt - 1]
                    val right = split.keys[split.splitAt]
                    assertEquals(KeyAction.Space, left.action)
                    assertEquals(left.action, right.action)
                    assertEquals(left.spokenLabel, right.spokenLabel)
                    assertNotSame(left, right)
                    assertTrue(left.width > 0f && right.width > 0f)
                }
            }
        }
    }

    @Test
    fun `qwerty splits at the key boundary nearest the center`() {
        val rows = KeyboardLayout.build(KeyboardLayout.Mode.LETTERS, false).rows.take(3).map(SplitKeyRow::from)
        val left = rows.map { row ->
            row.keys.take(row.splitAt).mapNotNull { (it.action as? KeyAction.Text)?.value }.joinToString("")
        }
        assertEquals(listOf("qwert", "asdfg", "zxcv"), left)
    }

    @Test
    fun `the center gap is inert and maps continuously for swipe coordinates`() {
        val row = SplitKeyRow.from(KeyboardLayout.build(KeyboardLayout.Mode.LETTERS, false).rows.first())
        assertEquals(5f, row.leftUnits, .001f)
        assertEquals(5f, row.rightUnits, .001f)
        assertFalse(SplitKeyRow.isGap(.42f))
        assertTrue(SplitKeyRow.isGap(.5f))
        assertFalse(SplitKeyRow.isGap(.58f))
        assertEquals(.5f, row.logicalX(SplitKeyRow.LEFT_END / 10f), .001f)
        assertEquals(5f, row.logicalX(SplitKeyRow.LEFT_END), .001f)
        assertEquals(5f, row.logicalX(.5f), .001f)
        assertEquals(5f, row.logicalX(SplitKeyRow.RIGHT_START), .001f)
        assertEquals(9.5f, row.logicalX(1f - SplitKeyRow.LEFT_END / 10f), .001f)
    }

    @Test
    fun `landscape presets default to standard and fit short windows`() {
        assertEquals(LandscapeKeyHeight.STANDARD, LandscapeKeyHeight.of(null))
        assertEquals(LandscapeKeyHeight.STANDARD, LandscapeKeyHeight.of("INVALID"))
        assertEquals(listOf(.8f, 1f, 1.2f), LandscapeKeyHeight.entries.map { it.scale })
        val preferred = 54f * LandscapeKeyHeight.TALLER.scale
        assertEquals(preferred, fitKeyRowHeight(preferred, 400f, 4.8f), .001f)
        assertEquals(40f, fitKeyRowHeight(preferred, 192f, 4.8f), .001f)
        assertEquals(1f, fitKeyRowHeight(preferred, 0f, 4.8f), .001f)
        assertFalse(KeyboardLayout.Mode.NUMBER.supportsSplit)
        assertFalse(KeyboardLayout.Mode.PHONE.supportsSplit)
        assertFalse(KeyboardLayout.Mode.DATETIME.supportsSplit)
    }
}
