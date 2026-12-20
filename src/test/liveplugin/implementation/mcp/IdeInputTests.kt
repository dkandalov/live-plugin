// AI content: slop
package liveplugin.implementation.mcp

import liveplugin.implementation.mcp.componentFocusedByClick
import liveplugin.implementation.mcp.describeListPopup
import liveplugin.implementation.mcp.nextFocusedComponent
import liveplugin.implementation.mcp.scrollByLines
import liveplugin.implementation.mcp.withEnabledEnterAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.Component
import java.awt.Container
import java.awt.Dimension
import java.awt.FocusTraversalPolicy
import java.awt.KeyboardFocusManager
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JTextArea
import javax.swing.JTextField
import javax.swing.KeyStroke

class IdeInputTests {
    @Test fun `describe popup with a list`() {
        val list = JList(arrayOf("Convert to String", "Open in browser"))
        val popup = JPanel().also { it.add(JPanel().also { panel -> panel.add(list) }) }
        assertEquals("popup list with nothing selected", describeListPopup(popup))

        list.selectedIndex = 1
        assertEquals("popup list with selected item 'Open in browser'", describeListPopup(popup))

        assertEquals("popup", describeListPopup(JPanel()))
    }

    @Test fun `scroll by the number of rows`() {
        val list = JList(Array(100) { "item $it" }).also { it.fixedCellHeight = 20 }
        val scrollPane = scrollPane(list)

        assertTrue(scrollByLines(list, 30))
        assertEquals(30 * 20, scrollPane.verticalScrollBar.value)
        assertTrue(scrollByLines(list, -10))
        assertEquals(20 * 20, scrollPane.verticalScrollBar.value)

        assertTrue(scrollByLines(list, Int.MAX_VALUE))
        assertEquals(100 * 20 - 200, scrollPane.verticalScrollBar.value)
        assertTrue(scrollByLines(list, Int.MIN_VALUE))
        assertEquals(0, scrollPane.verticalScrollBar.value)
    }

    @Test fun `don't scroll by rows if there is nothing to scroll or there are no rows`() {
        val shortList = JList(arrayOf("item")).also { it.fixedCellHeight = 20 }
        scrollPane(shortList)
        assertFalse(scrollByLines(shortList, 1))

        val panel = JPanel().also { it.preferredSize = Dimension(100, 1000) }
        scrollPane(panel)
        assertFalse(scrollByLines(panel, 1))

        assertFalse(scrollByLines(JPanel(), 1))
    }

    @Test fun `enter key notifies a text field without focus`() {
        val events = ArrayList<String>()
        val field = JTextField("some text").also { it.addActionListener { event -> events.add(event.actionCommand) } }
        pressEnter(field)
        assertEquals(emptyList<String>(), events)

        withEnabledEnterAction(field) { pressEnter(field) }
        assertEquals(listOf("some text"), events)

        pressEnter(field) // The original action is restored.
        assertEquals(listOf("some text"), events)
    }

    @Test fun `enter key doesn't notify a text field if a key listener consumes it`() {
        val events = ArrayList<String>()
        val field = JTextField("some text").also {
            it.addActionListener { events.add("action") }
            it.addKeyListener(object : KeyAdapter() {
                override fun keyPressed(e: KeyEvent) { events.add("key"); e.consume() }
            })
        }
        withEnabledEnterAction(field) { pressEnter(field) }
        assertEquals(listOf("key"), events)
    }

    @Test fun `click moves focus only to components which accept it`() {
        val field = JTextField()
        assertEquals(field, componentFocusedByClick(field))
        assertEquals(field, componentFocusedByClick(JLabel("icon").also { field.add(it) }))

        assertNull(componentFocusedByClick(JPanel()))
        assertNull(componentFocusedByClick(JLabel("label").also { JPanel().add(it) }))
        assertNull(componentFocusedByClick(JTextField().also { it.isEnabled = false }))
        assertNull(componentFocusedByClick(JButton().also { it.isFocusable = false }))
        assertNull(componentFocusedByClick(JButton().also { it.isRequestFocusEnabled = false }))
    }

    @Test fun `tab key moves focus to the next component`() {
        val (first, second) = listOf(JTextField(), JTextField())
        val textArea = JTextArea()
        val panel = JPanel().also {
            it.isFocusCycleRoot = true
            it.focusTraversalPolicy = object : FocusTraversalPolicy() {
                override fun getComponentAfter(root: Container, component: Component) = second
                override fun getComponentBefore(root: Container, component: Component) = first
                override fun getFirstComponent(root: Container) = first
                override fun getLastComponent(root: Container) = second
                override fun getDefaultComponent(root: Container) = first
            }
            it.add(first)
            it.add(second)
            it.add(textArea)
        }
        assertEquals(panel, first.focusCycleRootAncestor)
        assertEquals(second, nextFocusedComponent(first, KeyStroke.getKeyStroke("TAB")))
        assertEquals(first, nextFocusedComponent(second, KeyStroke.getKeyStroke("shift TAB")))

        assertNull(nextFocusedComponent(first, KeyStroke.getKeyStroke("ENTER")))
        assertNull(nextFocusedComponent(textArea, KeyStroke.getKeyStroke("TAB"))) // Inserts the tab character.
        assertNull(nextFocusedComponent(JTextField(), KeyStroke.getKeyStroke("TAB")))
    }

    private fun pressEnter(component: JComponent) =
        KeyboardFocusManager.getCurrentKeyboardFocusManager().redispatchEvent(
            component, KeyEvent(component, KeyEvent.KEY_PRESSED, System.currentTimeMillis(), 0, KeyEvent.VK_ENTER, KeyEvent.CHAR_UNDEFINED)
        )

    private fun scrollPane(view: JComponent) = JScrollPane(view).also {
        it.border = null
        it.horizontalScrollBarPolicy = JScrollPane.HORIZONTAL_SCROLLBAR_NEVER
        it.setSize(100, 200)
        it.doLayout()
        it.viewport.doLayout()
    }
}
