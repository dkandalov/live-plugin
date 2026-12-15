// AI content: slop
package liveplugin.implementation.actions.mcp

import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.impl.EditorComponentImpl
import com.intellij.util.concurrency.annotations.RequiresEdt
import java.awt.Color
import java.awt.Component
import java.awt.Container
import java.awt.Dialog
import java.awt.Font
import java.awt.Point
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.Window
import java.awt.image.BufferedImage
import java.lang.ref.WeakReference
import java.util.Locale
import javax.accessibility.AccessibleRole
import javax.accessibility.AccessibleState
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JList
import javax.swing.JPasswordField
import javax.swing.JTable
import javax.swing.JTree
import javax.swing.SwingUtilities
import javax.swing.text.JTextComponent

/** A UI element that can be clicked. [bounds] is its visible part on the screen. */
internal class UiMark(val role: String, val name: String, val state: String, val bounds: Rectangle, component: Component) {
    val component = WeakReference(component)
    val center get() = Point(bounds.centerX.toInt(), bounds.centerY.toInt())
    override fun toString() = "$role '$name'" + if (state.isEmpty()) "" else " [$state]"
}

/** Maps pixels and mark numbers of a screenshot to points on the screen. */
internal class ScreenshotMapping(private val area: Rectangle, private val scale: Double, val marks: List<UiMark>) {
    fun toScreen(x: Int, y: Int) = Point(area.x + (x / scale).toInt(), area.y + (y / scale).toInt())

    fun toImage(r: Rectangle) = Rectangle(
        ((r.x - area.x) * scale).toInt(), ((r.y - area.y) * scale).toInt(), (r.width * scale).toInt(), (r.height * scale).toInt()
    )
}

/** Windows which can be used at the moment, i.e. only the modal dialog and its popups if there is one. */
@RequiresEdt
internal fun notBlockedWindows(frame: Window): List<Window> = modalDialog(frame)?.withOwnedWindows() ?: projectWindows(frame)

@RequiresEdt
internal fun modalDialog(frame: Window): Dialog? = projectWindows(frame).filterIsInstance<Dialog>().lastOrNull { it.isModal }

internal val clickableRoles = setOf(
    AccessibleRole.PUSH_BUTTON, AccessibleRole.TOGGLE_BUTTON, AccessibleRole.CHECK_BOX, AccessibleRole.RADIO_BUTTON,
    AccessibleRole.COMBO_BOX, AccessibleRole.TEXT, AccessibleRole.PASSWORD_TEXT, AccessibleRole.HYPERLINK, AccessibleRole.SLIDER,
    AccessibleRole.MENU, AccessibleRole.MENU_ITEM, AccessibleRole.PAGE_TAB, AccessibleRole.SPIN_BOX,
)

/** Finds clickable elements in [windows], which should be ordered from bottom to top. */
@RequiresEdt
internal fun findMarks(windows: List<Window>): List<UiMark> =
    windows.flatMapIndexed { i, window ->
        val windowsAbove = windows.drop(i + 1)
        componentsIn(window).flatMap { marksOf(it) }.filter { mark ->
            val component = mark.component.get()
            mark.bounds.width >= 6 && mark.bounds.height >= 6 &&
                windowsAbove.none { it.bounds.contains(mark.center) } &&
                component != null && SwingUtilities.isDescendingFrom(deepestComponent(window, mark.center), component)
        }.toList()
    }.withoutNestedDuplicates()

/** Some components, e.g. status bar widgets, have the same name and role as their parent. */
internal fun List<UiMark>.withoutNestedDuplicates(): List<UiMark> =
    fold(ArrayList()) { result, mark ->
        val isDuplicate = result.any { it.role == mark.role && it.name == mark.name && it.bounds.contains(mark.bounds) }
        if (!isDuplicate) result.add(mark)
        result
    }

private fun componentsIn(component: Component): Sequence<Component> = sequence {
    if (!component.isShowing || (component is JComponent && component.visibleRect.isEmpty)) return@sequence
    yield(component)
    if (component is Container && component !is JComboBox<*>) component.components.forEach { yieldAll(componentsIn(it)) }
}

internal fun marksOf(component: Component): List<UiMark> {
    if (component !is JComponent) return emptyList()

    fun mark(role: String, name: String, state: String, bounds: Rectangle?): UiMark? {
        val visible = bounds?.intersection(component.visibleRect)?.takeIf { !it.isEmpty } ?: return null
        val location = component.locationOnScreen
        visible.translate(location.x, location.y)
        return UiMark(role, name.replace('\n', ' ').take(60), state, visible, component)
    }
    return when (component) {
        is JTree -> (0 until component.rowCount).mapNotNull { row ->
            val bounds = component.getRowBounds(row)?.takeIf { it.intersects(component.visibleRect) } ?: return@mapNotNull null
            mark("tree row", drawnText(component, row), if (component.isRowSelected(row)) "selected" else "", bounds)
        }
        is JList<*> -> (0 until component.model.size).mapNotNull { i ->
            // Check bounds first because getting text of all elements in a long list can be slow.
            val bounds = component.getCellBounds(i, i)?.takeIf { it.intersects(component.visibleRect) } ?: return@mapNotNull null
            mark("list item", drawnText(component, i), if (component.isSelectedIndex(i)) "selected" else "", bounds)
        }
        is JTable -> visibleRowsOf(component).mapNotNull { row ->
            val bounds = component.getCellRect(row, 0, true).also { it.x = 0; it.width = component.width }
            mark("table row", drawnText(component, row), if (component.isRowSelected(row)) "selected" else "", bounds)
        }
        is EditorComponentImpl -> {
            val fileName = (component.editor as? EditorEx)?.virtualFile?.name ?: ""
            listOfNotNull(mark("editor", fileName, "", component.visibleRect))
        }
        else -> {
            val context = component.accessibleContext ?: return emptyList()
            if (context.accessibleRole !in clickableRoles) return emptyList()
            listOfNotNull(mark(roleOf(component), nameOf(component), stateOf(component), component.visibleRect))
        }
    }
}

/** Doesn't check all rows because tables can be very long, e.g. Git log. */
internal fun visibleRowsOf(table: JTable): IntRange {
    val visible = table.visibleRect
    if (visible.isEmpty || table.rowCount == 0) return IntRange.EMPTY
    val first = table.rowAtPoint(Point(0, visible.y))
    val last = table.rowAtPoint(Point(0, visible.y + visible.height - 1))
    return if (first == -1) IntRange.EMPTY else first..(if (last == -1) table.rowCount - 1 else last)
}

internal fun deepestComponent(window: Window, screenPoint: Point): Component {
    val p = Point(screenPoint).also { SwingUtilities.convertPointFromScreen(it, window) }
    return deepestComponentAt(window, p) ?: window
}

/**
 * Skips the glass pane if it doesn't handle mouse events because AWT does the same.
 * E.g. the glass pane of the Settings window is always visible and covers everything in it.
 */
internal fun deepestComponentAt(container: Container, point: Point): Component? {
    val component = SwingUtilities.getDeepestComponentAt(container, point.x, point.y) ?: return null
    val rootPane = SwingUtilities.getRootPane(component)
    val isSkipped = component === rootPane?.glassPane && component.mouseListeners.isEmpty() && component.mouseMotionListeners.isEmpty()
    if (!isSkipped) return component
    val p = SwingUtilities.convertPoint(container, point, rootPane.layeredPane)
    return SwingUtilities.getDeepestComponentAt(rootPane.layeredPane, p.x, p.y)
}

internal fun stateOf(component: Component): String =
    listOfNotNull(
        "disabled".takeIf { !component.isEnabled },
        "checked".takeIf { component.accessibleContext?.accessibleStateSet?.contains(AccessibleState.CHECKED) == true },
        (component as? JTextComponent)?.takeIf { it !is JPasswordField }?.let { "text: '${it.text.take(40)}'" },
        (component as? JComboBox<*>)?.let { "value: '${drawnText(it)}'" },
    ).joinToString()

internal fun roleOf(component: Component): String =
    component.accessibleContext?.accessibleRole?.toDisplayString(Locale.ENGLISH) ?: "component"

internal fun nameOf(component: Component): String =
    listOf(component.accessibleContext?.accessibleName, (component as? JComponent)?.toolTipText, component.name)
        .firstOrNull { !it.isNullOrBlank() } ?: ""

/** Draws a box with a number around each mark. */
internal fun drawMarks(image: BufferedImage, mapping: ScreenshotMapping) {
    val graphics = image.createGraphics()
    try {
        graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        graphics.font = Font(Font.SANS_SERIF, Font.BOLD, 10)
        mapping.marks.forEachIndexed { i, mark ->
            val text = (i + 1).toString()
            val textWidth = graphics.fontMetrics.stringWidth(text) + 4
            val textHeight = graphics.fontMetrics.ascent + 1
            val r = mapping.toImage(mark.bounds)
            // Put numbers of tree rows on the right of the box to avoid hiding the text.
            val textX = if (mark.role == "tree row" && r.x + r.width + textWidth < image.width) r.x + r.width else r.x + r.width - textWidth

            graphics.color = Color(220, 0, 170)
            graphics.drawRect(r.x, r.y, r.width - 1, r.height - 1)
            graphics.fillRect(textX, r.y, textWidth, textHeight)
            graphics.color = Color.WHITE
            graphics.drawString(text, textX + 2, r.y + textHeight - 2)
        }
    } finally {
        graphics.dispose()
    }
}
