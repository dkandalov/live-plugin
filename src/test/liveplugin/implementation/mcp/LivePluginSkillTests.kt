// AI content: slop
package liveplugin.implementation.mcp

import liveplugin.implementation.mcp.livePluginSkillFiles
import liveplugin.implementation.mcp.readSkillFile
import org.junit.Assert.*
import org.junit.Test

class LivePluginSkillTests {
    private val files = livePluginSkillFiles("/path/to/live-plugins")

    @Test fun `returns main instructions without front matter`() {
        val text = readSkillFile("", files, intellijSourceCodePath = "")
        assertTrue(text, text.startsWith("# LivePlugin\n"))
        assertTrue(text.contains("`/path/to/live-plugins`"))
        assertFalse(text.contains("{{"))
    }

    @Test fun `says where IntelliJ source code is if its path is set`() {
        val path = System.getProperty("java.io.tmpdir")
        val text = readSkillFile("", files, intellijSourceCodePath = path)
        assertTrue(text, text.contains("The source is in `$path`"))
        assertFalse(text.contains("git clone"))
    }

    @Test fun `suggests cloning IntelliJ source code if its path is not set or doesn't exist`() {
        val text = readSkillFile("", files, intellijSourceCodePath = "")
        assertTrue(text, text.contains("The source is on GitHub") && text.contains("git clone"))
        assertFalse(text.contains("doesn't exist"))

        val wrongPathText = readSkillFile("", files, intellijSourceCodePath = "/no/such/folder")
        assertTrue(wrongPathText, wrongPathText.contains("`/no/such/folder`") && wrongPathText.contains("doesn't exist"))
        assertTrue(wrongPathText.contains("git clone"))
    }

    @Test fun `lists guides if there are any`() {
        val text = readSkillFile("", files, intellijSourceCodePath = "")
        val guides = files.keys.filter { it.startsWith("guides/") }
        guides.forEach { assertTrue(it, text.contains("]($it)")) }
        assertEquals(guides.isNotEmpty(), text.contains("## Guides"))
    }

    @Test fun `returns examples by path`() {
        assertTrue(readSkillFile("examples/popup-menu/plugin.kts", files, intellijSourceCodePath = "").contains("import"))
        assertEquals(readSkillFile("examples/popup-menu/plugin.kts", files, intellijSourceCodePath = ""), readSkillFile("./examples/popup-menu/plugin.kts", files, intellijSourceCodePath = ""))
    }

    @Test fun `returns source code of LivePlugin API`() {
        val text = readSkillFile("liveplugin/toolwindows.kt", files, intellijSourceCodePath = "")
        assertTrue(text, text.contains("fun LivePluginScript.registerIdeToolWindow("))
        assertTrue(files.keys.toString(), "liveplugin/implementation/pluginrunner/kotlin/LivePluginScript.kt" in files)
        assertTrue(files.keys.filter { it.startsWith("liveplugin/") }.all { it.endsWith(".kt") })
    }

    @Test fun `lists source files of LivePlugin API`() {
        val text = readSkillFile("", files, intellijSourceCodePath = "")
        val apiFiles = files.keys.filter { it.startsWith("liveplugin/") }
        assertTrue(apiFiles.isNotEmpty())
        apiFiles.forEach { assertTrue(it, text.contains("`$it`")) }
    }

    @Test fun `fails with the list of paths for unknown path`() {
        try {
            readSkillFile("guides/Unknown.md", files, intellijSourceCodePath = "")
            fail()
        } catch (e: Exception) {
            assertTrue(e.message, e.message!!.contains("examples/popup-menu/plugin.kts"))
        }
    }
}
