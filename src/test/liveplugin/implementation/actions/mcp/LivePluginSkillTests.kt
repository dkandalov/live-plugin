// AI content: slop
package liveplugin.implementation.actions.mcp

import org.junit.Assert.*
import org.junit.Test

class LivePluginSkillTests {
    private val files = livePluginSkillFiles("/path/to/live-plugins")

    @Test fun `returns main instructions without front matter`() {
        val text = readSkillFile("", files)
        assertTrue(text, text.startsWith("# LivePlugin\n"))
        assertTrue(text.contains("`/path/to/live-plugins`"))
        assertFalse(text.contains("{{"))
    }

    @Test fun `lists guides if there are any`() {
        val text = readSkillFile("", files)
        val guides = files.keys.filter { it.startsWith("guides/") }
        guides.forEach { assertTrue(it, text.contains("]($it)")) }
        assertEquals(guides.isNotEmpty(), text.contains("## Guides"))
    }

    @Test fun `returns examples by path`() {
        assertTrue(readSkillFile("examples/popup-menu/plugin.kts", files).contains("import"))
        assertEquals(readSkillFile("examples/popup-menu/plugin.kts", files), readSkillFile("./examples/popup-menu/plugin.kts", files))
    }

    @Test fun `fails with the list of paths for unknown path`() {
        try {
            readSkillFile("guides/Unknown.md", files)
            fail()
        } catch (e: Exception) {
            assertTrue(e.message, e.message!!.contains("examples/popup-menu/plugin.kts"))
        }
    }
}
