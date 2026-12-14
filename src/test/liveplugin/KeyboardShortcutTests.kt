package liveplugin

import com.intellij.openapi.actionSystem.KeyboardShortcut
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import javax.swing.KeyStroke

class KeyboardShortcutTests {
    @Test fun `valid keystrokes`() {
        assertEquals("ctrl shift H".toKeyboardShortcut(), shortcut("ctrl shift H"))
        assertEquals("alt C, alt D".toKeyboardShortcut(), shortcut("alt C", "alt D"))
        assertEquals("ctrl ;".toKeyboardShortcut(), shortcut("ctrl SEMICOLON"))
        assertEquals("cmd /, cmd .".toKeyboardShortcut(), shortcut("meta SLASH", "meta PERIOD"))
    }

    @Test fun `invalid keystrokes`() {
        listOf("", "ctrl h", "alt c, alt D", "alt C, alt d", "alt A, alt B, alt C").forEach { keyStroke ->
            val error = assertThrows(IllegalStateException::class.java) { keyStroke.toKeyboardShortcut() }
            assert(error.message!!.startsWith("Invalid keystroke '$keyStroke'"))
        }
    }

    private fun shortcut(first: String, second: String? = null) =
        KeyboardShortcut(KeyStroke.getKeyStroke(first), second?.let { KeyStroke.getKeyStroke(it) })
}
