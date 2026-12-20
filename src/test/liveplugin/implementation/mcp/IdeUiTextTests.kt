// AI content: slop
package liveplugin.implementation.mcp

import liveplugin.implementation.mcp.joinWithLimit
import liveplugin.implementation.mcp.uiTextOf
import org.junit.Assert.assertEquals
import org.junit.Test
import javax.swing.DefaultListCellRenderer
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JPasswordField
import javax.swing.JTable
import javax.swing.JTextField
import javax.swing.JTree
import javax.swing.tree.DefaultMutableTreeNode

class IdeUiTextTests {
    @Test fun `tree with expanded, collapsed and selected nodes`() {
        val root = node("root", node("src", node("Foo.kt"), node("Bar.kt")), node("build", node("Foo.class")))
        val tree = JTree(root)
        tree.expandRow(1)
        tree.setSelectionRow(2)

        assertText(tree, """
            |tree with 5 row(s), '+' is collapsed, '-' is expanded:
            |  - root
            |    - src
            |        Foo.kt [selected]
            |        Bar.kt
            |    + build
        """)

        tree.isRootVisible = false
        assertEquals("  - src", uiTextOf(tree).elementAt(1))
    }

    @Test fun `list and table`() {
        assertText(JList(arrayOf("one", "two")).also { it.selectedIndex = 1 }, """
            |list item 'one'
            |list item 'two' [selected]
        """)
        assertText(JTable(arrayOf(arrayOf<Any?>("a", 1), arrayOf<Any?>("b", null)), arrayOf("name", "value")), """
            |table row 'a | 1'
            |table row 'b | '
        """)
    }

    @Test fun `visible elements in nested panels`() {
        val panel = panel(
            panel(JLabel("<html>Some <b>label</b></html>"), JLabel("")),
            panel(JLabel("hidden")).also { it.isVisible = false },
            JButton("OK").also { it.isEnabled = false },
            JCheckBox("Enable", true),
            JTextField("some text").also { it.name = "field" },
        )
        assertText(panel, """
            |label 'Some label'
            |buttons: OK (disabled)
            |check box 'Enable' [checked]
            |text 'field': 'some text'
        """)
    }

    @Test fun `skip nested elements with the same name`() {
        val button = JButton("Run").also {
            it.add(JLabel("Run"))
            it.add(JLabel("Details"))
        }
        assertText(button, """
            |buttons: Run
            |label 'Details'
        """)
    }

    @Test fun `don't show passwords`() {
        assertText(JPasswordField("secret").also { it.name = "password" }, "password text 'password'")
    }

    @Test fun `group buttons and skip the ones without a name`() {
        val panel = panel(JButton("Expand").also { it.isEnabled = false }, JButton(), panel(JButton("Hide")), JLabel("text"), JButton("OK"))
        assertText(panel, """
            |buttons: Expand (disabled), Hide
            |label 'text'
            |buttons: OK
        """)
    }

    @Test fun `use text drawn by renderers`() {
        class Item(val name: String) {
            override fun toString() = "Item@123"
        }
        val listRenderer = object : DefaultListCellRenderer() {
            override fun getListCellRendererComponent(list: JList<*>?, value: Any?, index: Int, isSelected: Boolean, hasFocus: Boolean) =
                super.getListCellRendererComponent(list, (value as Item).name, index, isSelected, hasFocus)
        }
        assertText(JList(arrayOf(Item("one"))).also { it.cellRenderer = listRenderer }, "list item 'one'")
        assertText(JComboBox(arrayOf(Item("one"))).also { it.renderer = listRenderer; it.name = "combo" }, "combo box 'combo' [value: 'one']")

        val table = JTable(arrayOf(arrayOf<Any?>(Item("one"))), arrayOf("name"))
        table.setDefaultRenderer(Any::class.java) { _, value, _, _, _, _ -> panel(JLabel((value as Item).name), JLabel("hint")) }
        assertText(table, "table row 'one hint'")

        val tree = JTree(DefaultMutableTreeNode(Item("one")))
        tree.setCellRenderer { _, value, _, _, _, _, _ -> JLabel(((value as DefaultMutableTreeNode).userObject as Item).name) }
        assertEquals("    one", uiTextOf(tree).elementAt(1))
    }

    @Test fun `use toString if renderer fails or has no text`() {
        assertText(JList(arrayOf("one")).also { it.setCellRenderer { _, _, _, _, _ -> error("failed") } }, "list item 'one'")
        assertText(JList(arrayOf("one")).also { it.setCellRenderer { _, _, _, _, _ -> JPanel() } }, "list item 'one'")
    }

    @Test fun `table cells without text`() {
        val table = JTable(arrayOf(arrayOf<Any?>("drawn as blank", "custom-painted", true)), arrayOf("a", "b", "c"))
        table.columnModel.getColumn(0).setCellRenderer { _, _, _, _, _, _ -> JLabel("") }
        table.columnModel.getColumn(1).setCellRenderer { _, _, _, _, _, _ -> JPanel() }
        table.columnModel.getColumn(2).setCellRenderer { _, _, _, _, _, _ -> JCheckBox() }
        assertText(table, "table row ' | custom-painted | true'")
    }

    @Test fun `limit rows of each element`() {
        val panel = panel(JList(arrayOf("a", "b", "c")), JTable(3, 1), JList(arrayOf("d", "e")))
        assertEquals("""
            |list item 'a'
            |list item 'b'
            |... 1 more list items (use 'max_rows' to see more)
            |table row ''
            |table row ''
            |... 1 more table rows (use 'max_rows' to see more)
            |list item 'd'
            |list item 'e'
        """.trimMargin().trim(), uiTextOf(panel, maxRows = 2).joinToString("\n"))
    }

    @Test fun `limit characters`() {
        val note = "\n... (only the first 5 characters, use 'max_chars' to see more)"
        assertEquals("ab\ncd", sequenceOf("ab", "cd").joinWithLimit(5))
        assertEquals("ab\ncd$note", sequenceOf("ab", "cd", "ef").joinWithLimit(5))
        assertEquals("abcde$note", sequenceOf("abcdefgh").joinWithLimit(5))
    }

    private fun assertText(component: JComponent, expected: String) =
        assertEquals(expected.trimMargin().trim(), uiTextOf(component).joinToString("\n"))

    private fun node(name: String, vararg children: DefaultMutableTreeNode) =
        DefaultMutableTreeNode(name).also { node -> children.forEach { node.add(it) } }

    private fun panel(vararg children: JComponent) =
        JPanel().also { panel -> children.forEach { panel.add(it) } }
}
