// AI content: slop
package liveplugin.implementation.actions.mcp

import com.intellij.ide.DataManager
import com.intellij.mcpserver.McpToolCallResult
import com.intellij.mcpserver.McpToolCallResultContent
import com.intellij.mcpserver.mcpFail
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.openapi.wm.WindowManager
import com.intellij.openapi.wm.ex.ToolWindowEx
import com.intellij.util.concurrency.annotations.RequiresEdt
import kotlinx.coroutines.delay
import java.awt.Component
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.Window
import java.awt.image.BufferedImage
import java.awt.image.DataBufferInt
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.util.*
import javax.imageio.ImageIO
import kotlin.math.ceil

/** [area] is the part of the screen shown in the [image]. */
internal class IdeScreenshot(val image: BufferedImage, val area: Rectangle)

/** Finds components for the [target], which are ordered from bottom to top if there are several of them. */
@RequiresEdt
internal fun findIdeComponents(project: Project, target: String): List<Component> =
    when (target) {
        "frame"  -> {
            val frame = WindowManager.getInstance().getFrame(project) ?: mcpFail("No IDE frame for project '${project.name}'.")
            projectWindows(frame)
        }
        "editor" -> {
            val editor = FileEditorManager.getInstance(project).selectedEditor ?: mcpFail("No open editor.")
            listOf(editor.component)
        }
        else     -> {
            val manager = ToolWindowManager.getInstance(project)
            val visibleIds = manager.toolWindowIds.filter { manager.getToolWindow(it)?.isVisible == true }.sorted()
            val toolWindow = manager.getToolWindow(target)
                ?: mcpFail("Unknown target '$target'. Use 'frame', 'editor' or a tool window id. Visible tool windows: $visibleIds")
            if (!toolWindow.isVisible) mcpFail("Tool window '$target' is not visible. Visible tool windows: $visibleIds")
            // The decorator includes the header with the title and tabs.
            listOf((toolWindow as? ToolWindowEx)?.decorator ?: toolWindow.component)
        }
    }

/**
 * Paints IDE components into an image instead of capturing the screen (e.g. with [java.awt.Robot]), because this:
 * - works when the IDE is behind other windows, and never captures the windows of other applications;
 * - doesn't need the screen recording permission on macOS or a confirmation dialog on Wayland.
 * The downside is that native window decorations are not painted.
 */
@RequiresEdt
internal fun takeIdeScreenshot(project: Project, target: String, scale: Double): IdeScreenshot {
    val componentsWithBounds = findIdeComponents(project, target).map { it to Rectangle(it.locationOnScreen, it.size) }
    return IdeScreenshot(paint(componentsWithBounds, scale), componentsWithBounds.map { it.second }.reduce(Rectangle::union))
}

/**
 * Calls [takeImage] until the image is almost the same several times in a row.
 * Returns false if it was still changing after [maxAttempts], e.g. because of a progress indicator.
 */
internal suspend fun waitUntilStable(similarImages: Int = 3, maxAttempts: Int = 30, intervalMillis: Long = 100, takeImage: suspend () -> BufferedImage): Boolean {
    var lastImage = takeImage()
    var count = 0
    repeat(maxAttempts) {
        delay(intervalMillis)
        val image = takeImage()
        count = if (image.isSimilarTo(lastImage)) count + 1 else 0
        if (count == similarImages) return true
        lastImage = image
    }
    return false
}

/** Ignores small changes because some of them never stop, e.g. the memory indicator, caret blinking or small progress icons. */
internal fun BufferedImage.isSimilarTo(that: BufferedImage): Boolean {
    if (width != that.width || height != that.height) return false
    val pixels = (raster.dataBuffer as DataBufferInt).data
    val thatPixels = (that.raster.dataBuffer as DataBufferInt).data
    return pixels.indices.count { pixels[it] != thatPixels[it] } <= pixels.size / 1000
}

internal fun paintComponent(component: Component, scale: Double): BufferedImage =
    paint(listOf(component to component.size.let { Rectangle(0, 0, it.width, it.height) }), scale)

/** Paints components in the given order at their relative positions. */
internal fun paint(componentsWithBounds: List<Pair<Component, Rectangle>>, scale: Double): BufferedImage {
    val area = componentsWithBounds.map { it.second }.reduce(Rectangle::union)
    if (area.isEmpty) mcpFail("Can't take a screenshot because the component has zero size.")
    // Some IDE components fail to paint when their 1-pixel images are scaled to zero size, e.g. the window background gradient.
    if (scale < 0.5) return paint(componentsWithBounds, scale * 2).scaledTo(ceil(area.width * scale).toInt(), ceil(area.height * scale).toInt())

    val image = BufferedImage(ceil(area.width * scale).toInt(), ceil(area.height * scale).toInt(), BufferedImage.TYPE_INT_RGB)
    val graphics = image.createGraphics()
    try {
        graphics.scale(scale, scale)
        componentsWithBounds.forEach { (component, bounds) ->
            val componentGraphics = graphics.create(bounds.x - area.x, bounds.y - area.y, bounds.width, bounds.height)
            try {
                component.paint(componentGraphics)
            } finally {
                componentGraphics.dispose()
            }
        }
    } finally {
        graphics.dispose()
    }
    return image
}

private fun BufferedImage.scaledTo(width: Int, height: Int): BufferedImage {
    val result = BufferedImage(width, height, type)
    val graphics = result.createGraphics()
    try {
        graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        graphics.drawImage(this, 0, 0, width, height, null)
    } finally {
        graphics.dispose()
    }
    return result
}

/** Popups and dialogs are separate windows owned by the frame (or by each other), so painting the frame doesn't include them. */
internal fun Window.withOwnedWindows(): List<Window> =
    listOf(this) + ownedWindows.filter { it.isShowing && it.width > 0 && it.height > 0 }.flatMap { it.withOwnedWindows() }

/**
 * Besides windows owned by the [frame], includes separate windows of the same project, e.g. unpinned Settings or detached editors.
 * Windows are ordered from bottom to top. AWT doesn't know the actual order of separate windows (and the last focused window can be wrong
 * when the IDE is not the active application), so smaller ones are on top to make all of them at least partially visible.
 */
@RequiresEdt
internal fun projectWindows(frame: Window): List<Window> {
    fun projectOf(window: Window) = DataManager.getInstance().getDataContext(window).getData(CommonDataKeys.PROJECT)

    val project = projectOf(frame) ?: return frame.withOwnedWindows()
    val separateWindows = Window.getWindows()
        .filter { it !== frame && it.owner == null && it.isShowing && it.width > 0 && it.height > 0 && projectOf(it) === project }
    return smallerOnTop(separateWindows + frame).flatMap { it.withOwnedWindows() }
}

internal fun <T : Component> smallerOnTop(components: List<T>): List<T> =
    components.sortedByDescending { it.width.toLong() * it.height }

/** Saves [image] to a file and returns its path, and also the image itself if the IDE supports it. */
internal fun screenshotResult(image: BufferedImage, description: String = ""): McpToolCallResult {
    val bytes = ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
    val dir = Files.createDirectories(PathManager.getTempDir().resolve("live-plugin-screenshots"))
    val file = Files.write(Files.createTempFile(dir, "screenshot-", ".png"), bytes)

    val text = McpToolCallResultContent.Text("Saved ${image.width}x${image.height} screenshot to $file$description")
    return McpToolCallResult(listOfNotNull(text, imageContentOrNull(bytes)).toTypedArray())
}

/**
 * Uses reflection because `McpToolCallResultContent.Image(data, mimeType)` was added after 2026.3.1,
 * and LivePlugin is compiled against an older IDE version.
 */
private fun imageContentOrNull(pngBytes: ByteArray): McpToolCallResultContent? =
    try {
        Class.forName("com.intellij.mcpserver.McpToolCallResultContent\$Image", true, McpToolCallResultContent::class.java.classLoader)
            .getConstructor(String::class.java, String::class.java)
            .newInstance(Base64.getEncoder().encodeToString(pngBytes), "image/png") as McpToolCallResultContent
    } catch (_: ReflectiveOperationException) {
        null
    }
