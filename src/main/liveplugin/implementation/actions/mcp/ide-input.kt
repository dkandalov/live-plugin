// AI content: slop
package liveplugin.implementation.actions.mcp

import com.intellij.ide.DataManager
import com.intellij.mcpserver.mcpFail
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.editor.impl.EditorComponentImpl
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.keymap.KeymapManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.SystemInfo
import com.intellij.ui.popup.PopupDispatcher
import java.awt.AWTEvent
import java.awt.Component
import java.awt.Container
import java.awt.Dialog
import java.awt.KeyboardFocusManager
import java.awt.Point
import java.awt.Toolkit
import java.awt.Window
import java.awt.event.ActionEvent
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import java.awt.event.MouseWheelEvent
import java.lang.ref.WeakReference
import javax.swing.AbstractAction
import javax.swing.AbstractButton
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JList
import javax.swing.JScrollPane
import javax.swing.JTable
import javax.swing.JTextField
import javax.swing.JTree
import javax.swing.KeyStroke
import javax.swing.SwingUtilities
import javax.swing.text.JTextComponent

/**
 * Clicks and types in the IDE window [frame] (and its popups and dialogs), using positions from the last screenshot.
 *
 * It sends AWT events to the window instead of using [java.awt.Robot], so it doesn't move the mouse cursor,
 * works when the IDE is behind other windows, and can't click or type in other applications. Use it on the EDT.
 */
internal class IdeInput private constructor(private val frame: Window) {
    var mapping: ScreenshotMapping? = null
    private var lastClicked = WeakReference<Component>(null)
    private var expectedFocus: ExpectedFocus? = null

    fun pointOf(x: Int, y: Int, mark: Int): Point {
        val mapping = mapping ?: mcpFail("Take a screenshot with 'take_ide_screenshot' first.")
        if (mark <= 0) {
            if (x < 0 || y < 0) mcpFail("Specify either 'x' and 'y', or 'mark'.")
            return mapping.toScreen(x, y)
        }
        val uiMark = mapping.marks.getOrNull(mark - 1) ?: mcpFail("No mark $mark in the last screenshot, it has ${mapping.marks.size} mark(s).")
        // Compare with the current UI, so that an outdated number doesn't click something else.
        val window = windowAt(uiMark.center)
        val current = window?.let { findMarks(listOf(it)) }.orEmpty()
            .find { it.component.get() === uiMark.component.get() && it.role == uiMark.role && it.name == uiMark.name && it.bounds.contains(uiMark.center) }
        if (current == null) mcpFail("Mark $mark ($uiMark) is not at the same place anymore. Take a new screenshot.")
        return uiMark.center
    }

    /** Posts mouse events to the window, so that AWT finds the target component the same way as for native events. */
    fun click(point: Point, button: Int, count: Int): String {
        val window = notBlockedWindowAt(point)
        val target = deepestComponent(window, point)
        val description = describe(target, point)
        lastClicked = WeakReference(target)
        if (window.isFocused) expectedFocus = null
        else componentFocusedByClick(target)?.let { expectFocus(window, it) }

        val p = Point(point).also { SwingUtilities.convertPointFromScreen(it, window) }
        fun post(id: Int, modifiers: Int, clickCount: Int, popupTrigger: Boolean, button: Int) =
            post(MouseEvent(window, id, System.currentTimeMillis(), modifiers, p.x, p.y, clickCount, popupTrigger, button))

        val isRight = button == MouseEvent.BUTTON3
        moveMouse(window, p) {
            for (n in 1..count) {
                post(MouseEvent.MOUSE_PRESSED, InputEvent.getMaskForButton(button), n, isRight && !SystemInfo.isWindows, button)
                post(MouseEvent.MOUSE_RELEASED, 0, n, isRight && SystemInfo.isWindows, button)
                post(MouseEvent.MOUSE_CLICKED, 0, n, false, button)
            }
        }
        return description
    }

    /** Only moves the mouse from the IDE point of view, the mouse cursor stays where it is. */
    fun hover(point: Point): String {
        val window = notBlockedWindowAt(point)
        val p = Point(point).also { SwingUtilities.convertPointFromScreen(it, window) }
        moveMouse(window, p)
        return describe(deepestComponent(window, point), point)
    }

    /**
     * Moves the mouse in two steps because IDE popups with lists (e.g. intentions) ignore the first move after they are shown,
     * and also ignore clicks on the items which were not selected by moving the mouse.
     * The second move is posted after the first one is dispatched, otherwise AWT merges them into one event.
     */
    private fun moveMouse(window: Window, p: Point, then: () -> Unit = {}) {
        fun postMove(x: Int) =
            post(MouseEvent(window, MouseEvent.MOUSE_MOVED, System.currentTimeMillis(), 0, x, p.y, 0, false, MouseEvent.NOBUTTON))

        postMove(if (p.x > 0) p.x - 1 else p.x + 1)
        SwingUtilities.invokeLater {
            postMove(p.x)
            then()
        }
    }

    fun scroll(point: Point, lines: Int): String {
        val window = notBlockedWindowAt(point)
        val target = deepestComponent(window, point)
        val description = describe(target, point)
        if (!scrollByLines(target, lines)) {
            val p = Point(point).also { SwingUtilities.convertPointFromScreen(it, window) }
            post(MouseWheelEvent(window, MouseEvent.MOUSE_WHEEL, System.currentTimeMillis(), 0, p.x, p.y, 0, false, MouseWheelEvent.WHEEL_UNIT_SCROLL, 1, lines))
        }
        return description
    }

    fun type(text: String): String {
        val target = inputTarget()
        text.replace("\r\n", "\n").forEach { char ->
            if (char == '\n') press(target, KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0))
            else later(target) { send(target, KeyEvent(target, KeyEvent.KEY_TYPED, System.currentTimeMillis(), 0, KeyEvent.VK_UNDEFINED, char)) }
        }
        return describe(target)
    }

    /** Returns a function that describes the component which got the key. Use it after the key is processed. */
    fun press(keyStroke: KeyStroke): () -> String = press(inputTarget(), keyStroke)

    /**
     * Performs the IDE action that has the shortcut and is enabled for the component, otherwise sends the key to the component.
     * It's necessary because IDE looks for the action using the focus owner which is null when the IDE is not the active application.
     * Like in the IDE, popups with lists (e.g. intentions) get the key first, even if the focus is in the editor.
     */
    private fun press(target: Component, keyStroke: KeyStroke): () -> String {
        var receiver = describe(target)
        later(target) {
            val popup = showingListPopup()
            if (popup != null) {
                // Describe the popup in advance because the key can close it, or open a modal dialog and not return until it's closed.
                receiver = describeListPopup(popup)
                val isHandled = PopupDispatcher.getInstance().dispatchKeyEvent(keyEvent(target, KeyEvent.KEY_PRESSED, keyStroke))
                if (isHandled) {
                    if (popup.isShowing) receiver = describeListPopup(popup)
                    return@later
                }
                receiver = describe(target)
            }
            pressInComponent(target, keyStroke)
        }
        return { receiver }
    }

    private fun pressInComponent(target: Component, keyStroke: KeyStroke) {
        val dataContext = DataManager.getInstance().getDataContext(target)
        for (id in KeymapManager.getInstance().activeKeymap.getActionIds(keyStroke)) {
            val action = ActionManager.getInstance().getAction(id) ?: continue
            val event = AnActionEvent.createEvent(action, dataContext, null, ActionPlaces.KEYBOARD_SHORTCUT, ActionUiKind.NONE, null)
            ActionUtil.updateAction(action, event)
            if (event.presentation.isEnabled) {
                ActionUtil.performAction(action, event)
                return
            }
        }
        val window = SwingUtilities.getWindowAncestor(target)
        if (window != null && !window.isFocused) {
            val next = nextFocusedComponent(target, keyStroke)
            if (next != null) return expectFocus(window, next)
        }
        withEnabledEnterAction(target) {
            listOf(KeyEvent.KEY_PRESSED, KeyEvent.KEY_RELEASED).forEach { send(target, keyEvent(target, it, keyStroke)) }
        }
    }

    private fun keyEvent(target: Component, id: Int, keyStroke: KeyStroke) =
        KeyEvent(target, id, System.currentTimeMillis(), keyStroke.modifiers, keyStroke.keyCode, KeyEvent.CHAR_UNDEFINED)

    /** Checks the window because the popup can be in another project. */
    private fun showingListPopup(): Component? =
        PopupDispatcher.getInstance().component?.takeIf { it.isShowing && SwingUtilities.getWindowAncestor(it) in notBlockedWindows(frame) }

    /** Clicked component or the one which got the focus after the click, e.g. because of the tab key. */
    private fun inputTarget(): Component {
        val clicked = lastClicked.get()?.takeIf { it.isShowing } ?: mcpFail("Click the component to type into first.")
        val window = SwingUtilities.getWindowAncestor(clicked) ?: clicked as? Window ?: mcpFail("Click the component to type into first.")
        failIfBlocked(window)
        return focusedIn(window) ?: clicked
    }

    private fun expectFocus(window: Window, component: Component) {
        expectedFocus = ExpectedFocus(WeakReference(component), WeakReference(window.mostRecentFocusOwner))
    }

    /** Uses [expectedFocus] until the actual focus changes, e.g. because the IDE moved it to another component. */
    private fun focusedIn(window: Window): Component? {
        val actual = window.mostRecentFocusOwner
        val expected = expectedFocus?.takeIf { it.actualFocus.get() === actual }?.component?.get()
            ?.takeIf { it.isShowing && SwingUtilities.getWindowAncestor(it) === window }
        return expected ?: actual?.takeIf { it.isShowing }
    }

    /**
     * Component to run IDE actions in: the focused one or, if it has nothing to do with files, the selected editor.
     * It uses the focus inside the IDE window, i.e. it works when the IDE is not the active application.
     */
    fun actionContext(project: Project): Component {
        val window = modalDialog(frame) ?: frame
        val focused = focusedIn(window) ?: window
        if (window is Dialog || DataManager.getInstance().getDataContext(focused).getData(CommonDataKeys.VIRTUAL_FILE) != null) return focused
        val editor = FileEditorManager.getInstance(project).selectedEditor ?: return focused
        return (editor.preferredFocusedComponent ?: editor.component).takeIf { it.isShowing } ?: focused
    }

    /** The code runs later because it can open a modal dialog, and the MCP tool shouldn't wait until the dialog is closed. */
    private fun later(target: Component, f: () -> Unit) =
        ApplicationManager.getApplication().invokeLater(f, ModalityState.stateForComponent(target))

    private fun send(target: Component, event: KeyEvent) =
        KeyboardFocusManager.getCurrentKeyboardFocusManager().redispatchEvent(target, event)

    private fun post(event: AWTEvent) = Toolkit.getDefaultToolkit().systemEventQueue.postEvent(event)

    private fun windowAt(point: Point): Window? = projectWindows(frame).lastOrNull { it.bounds.contains(point) }

    private fun notBlockedWindowAt(point: Point): Window =
        (windowAt(point) ?: mcpFail("The point is outside of the IDE windows.")).also { failIfBlocked(it) }

    private fun failIfBlocked(window: Window) {
        if (window !in notBlockedWindows(frame)) mcpFail("The window is blocked by the modal dialog '${modalDialog(frame)?.title}'.")
    }

    companion object {
        private var current: IdeInput? = null

        /** Keeps the state only for the last used [frame]. */
        fun of(frame: Window): IdeInput = current?.takeIf { it.frame === frame } ?: IdeInput(frame).also { current = it }
    }
}

/**
 * The [component] that would have the focus if its window was active.
 * It's necessary because Java can ignore focus requests (e.g. in dialogs) when the IDE is not the active application.
 * [actualFocus] is the most recent focus owner of the window at that moment.
 */
private class ExpectedFocus(val component: WeakReference<Component>, val actualFocus: WeakReference<Component>)

/** Returns null if clicking the [component] doesn't move the focus, e.g. because it's a label or a toolbar button. */
internal fun componentFocusedByClick(component: Component): Component? =
    generateSequence(component) { it.parent }.filterIsInstance<JComponent>()
        .find { it is JTextComponent || it is AbstractButton || it is JComboBox<*> || it is JTree || it is JList<*> || it is JTable }
        ?.takeIf { it.isFocusable && it.isEnabled && it.isRequestFocusEnabled }

/** Returns null if the [keyStroke] doesn't move the focus from the [component]. */
internal fun nextFocusedComponent(component: Component, keyStroke: KeyStroke): Component? {
    if (!component.focusTraversalKeysEnabled) return null
    val root = component.focusCycleRootAncestor ?: return null
    val policy = root.focusTraversalPolicy ?: return null
    return when (keyStroke) {
        in component.getFocusTraversalKeys(KeyboardFocusManager.FORWARD_TRAVERSAL_KEYS)  -> policy.getComponentAfter(root, component)
        in component.getFocusTraversalKeys(KeyboardFocusManager.BACKWARD_TRAVERSAL_KEYS) -> policy.getComponentBefore(root, component)
        else                                                                             -> null
    }
}

/**
 * Makes the enter key notify action listeners of a text field without the focus, e.g. when the IDE is not the active application.
 * By default, Swing notifies the focused text field, which is not necessarily the one that gets the key event.
 * It replaces the action instead of notifying listeners directly, so that key listeners and other key bindings still work.
 */
internal fun withEnabledEnterAction(component: Component, f: () -> Unit) {
    val actionName = JTextField.notifyAction
    val isReplaced = component is JTextField && component.actionListeners.isNotEmpty() && !component.isFocusOwner &&
        component.actionMap.get(actionName)?.javaClass?.name == "javax.swing.JTextField\$NotifyAction"
    if (!isReplaced) return f()

    val actionMap = component.actionMap
    actionMap.put(actionName, object : AbstractAction() {
        override fun actionPerformed(e: ActionEvent) = component.postActionEvent()
    })
    try {
        f()
    } finally {
        actionMap.remove(actionName)
    }
}

/**
 * Scrolls the closest scroll pane around the [component] by the exact number of lines (or rows).
 * It doesn't use mouse wheel events because IDE scrolls less than a line for each unit of the wheel rotation.
 * Returns false if there is nothing to scroll, or the content doesn't have lines.
 */
internal fun scrollByLines(component: Component, lines: Int): Boolean {
    val scrollPane = generateSequence(component) { it.parent }.filterIsInstance<JScrollPane>()
        .find { pane -> pane.verticalScrollBar?.let { it.maximum - it.minimum > it.visibleAmount } == true } ?: return false
    val lineHeight = lineHeightOf(scrollPane.viewport?.view ?: return false)?.takeIf { it > 0 } ?: return false
    val scrollBar = scrollPane.verticalScrollBar
    val value = scrollBar.value + lines.toLong() * lineHeight
    scrollBar.value = value.coerceIn(scrollBar.minimum.toLong(), (scrollBar.maximum - scrollBar.visibleAmount).toLong()).toInt()
    return true
}

private fun lineHeightOf(component: Component): Int? =
    when (component) {
        is EditorComponentImpl -> component.editor.lineHeight
        is JTree               -> component.getRowBounds(0)?.height
        is JList<*>            -> component.getCellBounds(0, 0)?.height
        is JTable              -> component.rowHeight
        else                   -> null
    }

internal fun describe(component: Component, screenPoint: Point? = null): String {
    val mark = if (screenPoint == null) null else marksOf(component).find { it.bounds.contains(screenPoint) }
    return mark?.toString() ?: "${roleOf(component)} '${nameOf(component)}' (${component.javaClass.name.substringAfterLast('.')})"
}

internal fun describeListPopup(popup: Component): String {
    fun findList(component: Component): JList<*>? =
        component as? JList<*> ?: (component as? Container)?.components?.firstNotNullOfOrNull { findList(it) }

    val list = findList(popup) ?: return "popup"
    return "popup list with " + if (list.isSelectionEmpty) "nothing selected" else "selected item '${drawnText(list, list.selectedIndex)}'"
}
