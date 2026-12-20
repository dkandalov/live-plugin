// AI content: slop
package liveplugin.implementation.mcp

import com.intellij.mcpserver.McpExpectedError
import kotlinx.coroutines.runBlocking
import liveplugin.implementation.mcp.isSimilarTo
import liveplugin.implementation.mcp.paint
import liveplugin.implementation.mcp.paintComponent
import liveplugin.implementation.mcp.smallerOnTop
import liveplugin.implementation.mcp.waitUntilStable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.awt.Color
import java.awt.Dimension
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Rectangle
import javax.swing.JPanel

class IdeScreenshotTests {
    @Test fun `smaller windows are on top and the last one is on top of the same size`() {
        val small = JPanel().also { it.setSize(10, 10) }
        val big = JPanel().also { it.setSize(100, 100) }
        val frame = JPanel().also { it.setSize(100, 100) }
        assertEquals(listOf(big, frame, small), smallerOnTop(listOf(small, big, frame)))
    }

    @Test fun `paint a component with scale`() {
        val image = paintComponent(panel(Color.RED, 30, 20), scale = 2.0)

        assertEquals(60, image.width)
        assertEquals(40, image.height)
        assertEquals(Color.RED, Color(image.getRGB(59, 39)))
    }

    @Test fun `paint components at their relative positions, the last one on top`() {
        val image = paint(
            listOf(
                panel(Color.RED, 100, 50) to Rectangle(200, 100, 100, 50),
                panel(Color.GREEN, 20, 10) to Rectangle(210, 110, 20, 10),
                panel(Color.BLUE, 20, 10) to Rectangle(190, 90, 20, 10), // Sticks out of the first component
            ), scale = 1.0
        )

        assertEquals(110, image.width)
        assertEquals(60, image.height)
        assertEquals(Color.BLUE, Color(image.getRGB(0, 0)))
        assertEquals(Color.RED, Color(image.getRGB(100, 50)))
        assertEquals(Color.GREEN, Color(image.getRGB(25, 25)))
    }

    @Test fun `don't paint components at small scale because some of them fail`() {
        val component = object : JPanel() {
            override fun paint(g: Graphics) {
                check((g as Graphics2D).transform.scaleX >= 0.5)
                g.color = Color.RED
                g.fillRect(0, 0, width, height)
            }
        }
        component.setSize(101, 50)
        listOf(0.4 to Dimension(41, 20), 0.25 to Dimension(26, 13), 0.1 to Dimension(11, 5)).forEach { (scale, size) ->
            val image = paintComponent(component, scale)
            assertEquals(size, Dimension(image.width, image.height))
            assertEquals(Color.RED.rgb, image.getRGB(image.width / 2, image.height / 2))
        }
    }

    @Test fun `fail if component has zero size`() {
        assertThrows(McpExpectedError::class.java) { paintComponent(panel(Color.RED, 0, 0), scale = 1.0) }
    }

    @Test fun `wait until images stop changing`() = runBlocking {
        val colors = listOf(Color.RED, Color.RED, Color.GREEN, Color.BLUE).iterator()
        var count = 0
        val isStable = waitUntilStable(similarImages = 3, maxAttempts = 10, intervalMillis = 1) {
            count++
            paintComponent(panel(if (colors.hasNext()) colors.next() else Color.BLUE, 10, 10), scale = 1.0)
        }
        assertEquals(true, isStable)
        assertEquals(7, count)
    }

    @Test fun `ignore small changes between images`() {
        val image = paintComponent(panel(Color.RED, 100, 100), scale = 1.0)
        val changedImage = paintComponent(panel(Color.RED, 100, 100), scale = 1.0)
        fun changePixels(n: Int) = (0 until n).forEach { changedImage.setRGB(it, 0, Color.BLUE.rgb) }

        changePixels(10)
        assertEquals(true, image.isSimilarTo(changedImage))
        changePixels(11)
        assertEquals(false, image.isSimilarTo(changedImage))
        assertEquals(false, image.isSimilarTo(paintComponent(panel(Color.RED, 100, 99), scale = 1.0)))
    }

    @Test fun `stop waiting if images keep changing`() = runBlocking {
        var count = 0
        val isStable = waitUntilStable(similarImages = 3, maxAttempts = 10, intervalMillis = 1) {
            paintComponent(panel(Color(count++), 10, 10), scale = 1.0)
        }
        assertEquals(false, isStable)
        assertEquals(11, count)
    }

    private fun panel(color: Color, width: Int, height: Int) = JPanel().also {
        it.background = color
        it.setSize(width, height)
    }
}
