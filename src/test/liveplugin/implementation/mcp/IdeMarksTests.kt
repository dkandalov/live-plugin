// AI content: slop
package liveplugin.implementation.mcp

import liveplugin.implementation.mcp.ScreenshotMapping
import liveplugin.implementation.mcp.UiMark
import liveplugin.implementation.mcp.deepestComponentAt
import liveplugin.implementation.mcp.drawMarks
import liveplugin.implementation.mcp.visibleRowsOf
import liveplugin.implementation.mcp.withoutNestedDuplicates
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import java.awt.Color
import java.awt.Point
import java.awt.Rectangle
import java.awt.event.MouseAdapter
import java.awt.image.BufferedImage
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JRootPane
import javax.swing.JScrollPane
import javax.swing.JTable

class IdeMarksTests {
    private val area = Rectangle(100, 50, 200, 100)

    @Test fun `map pixels of a scaled screenshot to the screen and back`() {
        val mapping = ScreenshotMapping(area, scale = 2.0, marks = emptyList())

        assertEquals(Point(100, 50), mapping.toScreen(0, 0))
        assertEquals(Point(110, 70), mapping.toScreen(20, 40))
        assertEquals(Rectangle(20, 40, 60, 80), mapping.toImage(Rectangle(110, 70, 30, 40)))
    }

    @Test fun `remove nested elements with the same name and role`() {
        val marks = listOf(
            mark("push button", "4 spaces", Rectangle(0, 0, 100, 20)),
            mark("push button", "4 spaces", Rectangle(10, 0, 50, 20)),
            mark("push button", "UTF-8", Rectangle(10, 0, 50, 20)),
            mark("push button", "4 spaces", Rectangle(200, 0, 100, 20)),
        )
        assertEquals(listOf(marks[0], marks[2], marks[3]), marks.withoutNestedDuplicates())
    }

    @Test fun `draw marks only around elements`() {
        val image = BufferedImage(200, 100, BufferedImage.TYPE_INT_RGB)
        drawMarks(image, ScreenshotMapping(area, scale = 1.0, marks = listOf(mark("push button", "OK", Rectangle(120, 70, 50, 20)))))

        assertNotEquals(Color.BLACK.rgb, image.getRGB(20, 20))
        assertEquals(Color.BLACK.rgb, image.getRGB(25, 30))
        assertEquals(Color.BLACK.rgb, image.getRGB(0, 0))
    }

    @Test fun `find components under a glass pane which doesn't handle mouse events`() {
        val button = JButton().also { it.setBounds(0, 0, 50, 50) }
        val rootPane = JRootPane().also {
            it.contentPane.layout = null
            it.contentPane.add(button)
            it.setSize(100, 100)
            it.doLayout()
            it.layeredPane.doLayout()
            it.contentPane.setSize(100, 100)
        }
        assertEquals(button, deepestComponentAt(rootPane, Point(10, 10)))

        rootPane.glassPane.isVisible = true
        assertEquals(button, deepestComponentAt(rootPane, Point(10, 10)))

        rootPane.glassPane.addMouseListener(object : MouseAdapter() {})
        assertEquals(rootPane.glassPane, deepestComponentAt(rootPane, Point(10, 10)))
    }

    @Test fun `find visible rows of a table`() {
        val table = JTable(100, 2).also { it.rowHeight = 20; it.tableHeader = null }
        val scrollPane = scrollPane(table)
        assertEquals(0..9, visibleRowsOf(table))

        scrollPane.verticalScrollBar.value = 50 * 20 + 10
        assertEquals(50..60, visibleRowsOf(table))

        scrollPane.verticalScrollBar.value = scrollPane.verticalScrollBar.maximum
        assertEquals(90..99, visibleRowsOf(table))

        val shortTable = JTable(3, 2).also { it.rowHeight = 20; it.tableHeader = null; it.fillsViewportHeight = true }
        scrollPane(shortTable)
        assertEquals(0..2, visibleRowsOf(shortTable))

        assertEquals(IntRange.EMPTY, visibleRowsOf(JTable(0, 2).also { scrollPane(it) }))
    }

    private fun scrollPane(view: JComponent) = JScrollPane(view).also {
        it.border = null
        it.horizontalScrollBarPolicy = JScrollPane.HORIZONTAL_SCROLLBAR_NEVER
        it.setSize(100, 200)
        it.doLayout()
        it.viewport.doLayout()
    }

    private fun mark(role: String, name: String, bounds: Rectangle) = UiMark(role, name, "", bounds, JPanel())
}
