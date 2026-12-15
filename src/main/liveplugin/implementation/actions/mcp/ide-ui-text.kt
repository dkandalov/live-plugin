// AI content: slop
package liveplugin.implementation.actions.mcp

import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.impl.EditorComponentImpl
import com.intellij.openapi.util.text.StringUtil
import com.intellij.ui.SimpleColoredComponent
import com.intellij.util.concurrency.annotations.RequiresEdt
import java.awt.Component
import java.awt.Container
import java.awt.Dialog
import java.util.concurrent.CancellationException
import javax.accessibility.AccessibleRole
import javax.swing.AbstractButton
import javax.swing.JComboBox
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JPasswordField
import javax.swing.JTable
import javax.swing.JTree
import javax.swing.text.JTextComponent

/**
 * Describes UI elements as lines of text, including the ones which are scrolled out of view.
 * Lines are calculated lazily because trees and tables can be large.
 * Each tree, list, table and console has at most [maxRows] rows, so that a large one doesn't hide everything after it.
 */
@RequiresEdt
internal fun uiTextOf(component: Component, maxRows: Int = Int.MAX_VALUE): Sequence<String> = sequence {
    val buttons = mutableListOf<String>()
    uiLinesOf(component, maxRows).forEach { line ->
        if (line.isButton) buttons.add(line.text)
        else {
            if (buttons.isNotEmpty()) yield("buttons: " + buttons.joinToString())
            buttons.clear()
            yield(line.text)
        }
    }
    if (buttons.isNotEmpty()) yield("buttons: " + buttons.joinToString())
}

/** Joins lines until there are [maxChars] characters. */
internal fun Sequence<String>.joinWithLimit(maxChars: Int): String {
    val result = StringBuilder()
    for (line in this) {
        if (result.length + (if (result.isEmpty()) 0 else 1) + line.length > maxChars) {
            if (result.isEmpty()) result.append(line.take(maxChars))
            return result.append("\n... (only the first $maxChars characters, use 'max_chars' to see more)").toString()
        }
        if (result.isNotEmpty()) result.append('\n')
        result.append(line)
    }
    return result.toString()
}

private class UiLine(val text: String, val name: String? = null, val isButton: Boolean = false)

private fun uiLinesOf(component: Component, maxRows: Int): Sequence<UiLine> = sequence {
    if (!component.isVisible) return@sequence
    when (component) {
        is JTree               -> yieldLines(treeText(component, maxRows))
        is JList<*>            -> yieldLines(rows(component.model.size, maxRows, "list items") { i ->
            "list item '${drawnText(component, i)}'" + selected(component.isSelectedIndex(i))
        })
        is JTable              -> yieldLines(rows(component.rowCount, maxRows, "table rows") { row ->
            "table row '${drawnText(component, row)}'" + selected(component.isRowSelected(row))
        })
        is EditorComponentImpl -> yieldLines(editorText(component, maxRows))
        is JPasswordField      -> yield(UiLine("password text '${nameOf(component)}'"))
        is JTextComponent      -> yield(UiLine("text '${nameOf(component)}': '${oneLine(component.text, maxLength = 1000)}'"))
        is JComboBox<*>        -> yield(UiLine(clickableText(component)))
        else                   -> {
            val label = when (component) {
                is JLabel                 -> component.text
                is SimpleColoredComponent -> component.getCharSequence(false).toString()
                else                      -> null
            }
            val children = if (component is Container) component.components.asSequence().flatMap { uiLinesOf(it, maxRows) } else emptySequence()
            if (component is Dialog) yield(UiLine("dialog '${oneLine(component.title)}':"))

            val role = component.accessibleContext?.accessibleRole
            if (role in clickableRoles) {
                val name = oneLine(nameOf(component))
                if (role != AccessibleRole.PUSH_BUTTON) yield(UiLine(clickableText(component), name))
                else if (name.isNotEmpty()) {
                    val state = stateOf(component)
                    yield(UiLine(name + if (state.isEmpty()) "" else " ($state)", name, isButton = true))
                }
                // Tabs and some buttons have nested elements with the same name.
                yieldAll(children.filterNot { it.name == name || it.text.contains("'$name'") })
            } else {
                if (!label.isNullOrBlank()) yield(UiLine("label '${oneLine(label, maxLength = 1000)}'"))
                yieldAll(children)
            }
        }
    }
}

private suspend fun SequenceScope<UiLine>.yieldLines(lines: Sequence<String>) = yieldAll(lines.map { UiLine(it) })

private fun rows(count: Int, maxRows: Int, description: String, textOf: (Int) -> String) = sequence {
    for (row in 0 until minOf(count, maxRows)) yield(textOf(row))
    if (count > maxRows) yield("... ${count - maxRows} more $description (use 'max_rows' to see more)")
}

private fun treeText(tree: JTree, maxRows: Int) = sequence {
    yield("tree with ${tree.rowCount} row(s), '+' is collapsed, '-' is expanded:")
    yieldAll(rows(tree.rowCount, maxRows, "tree rows") { row ->
        val path = tree.getPathForRow(row)
        val sign = if (tree.model.isLeaf(path.lastPathComponent)) " " else if (tree.isExpanded(row)) "-" else "+"
        val depth = path.pathCount - (if (tree.isRootVisible) 1 else 2)
        "  ".repeat(depth + 1) + "$sign ${drawnText(tree, row)}" + selected(tree.isRowSelected(row))
    })
}

/** Includes text only for editors without a file, e.g. consoles, because files can be read with other tools. */
private fun editorText(component: EditorComponentImpl, maxRows: Int) = sequence {
    val file = (component.editor as? EditorEx)?.virtualFile
    val lines = component.editor.document.immutableCharSequence.trimEnd().lines()
    if (file != null) yield("editor '${file.name}' with ${lines.size} line(s)")
    else {
        // Limit the size here to keep the last lines, which are the most useful ones in a console.
        var size = 0
        val lastLines = lines.takeLast(maxRows).map { it.take(1000) }.takeLastWhile { size += it.length; size <= MAX_CONSOLE_CHARS }
        yield("editor without a file, last ${lastLines.size} of ${lines.size} line(s):")
        yieldAll(lastLines.map { "  $it" })
    }
}

private const val MAX_CONSOLE_CHARS = 10_000

// Text of rows is taken from renderers because toString() of the underlying objects can be different from what is drawn on the screen.

internal fun drawnText(tree: JTree, row: Int): String {
    val value = tree.getPathForRow(row).lastPathComponent
    return drawnText(value) {
        tree.cellRenderer?.getTreeCellRendererComponent(tree, value, tree.isRowSelected(row), tree.isExpanded(row), tree.model.isLeaf(value), row, false)
    }
}

internal fun <T> drawnText(list: JList<T>, index: Int): String {
    val value = list.model.getElementAt(index)
    return drawnText(value) {
        list.cellRenderer?.getListCellRendererComponent(list, value, index, list.isSelectedIndex(index), false)
    }
}

internal fun <T> drawnText(comboBox: JComboBox<T>): String {
    @Suppress("UNCHECKED_CAST")
    val value = comboBox.selectedItem as T?
    return drawnText(value) {
        if (value == null) null else comboBox.renderer?.getListCellRendererComponent(JList(), value, -1, false, false)
    }
}

internal fun drawnText(table: JTable, row: Int): String =
    (0 until table.columnCount).joinToString(" | ") { drawnText(table, row, it) }

private fun drawnText(table: JTable, row: Int, column: Int): String =
    // Cells can be blank on purpose, e.g. the repository column in Git log when there is only one repository.
    drawnText(table.getValueAt(row, column), canBeBlank = true) { table.prepareRenderer(table.getCellRenderer(row, column), row, column) }

private fun drawnText(value: Any?, canBeBlank: Boolean = false, renderer: () -> Component?): String {
    val text = try {
        renderer()?.let { textIn(it) }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null // Renderers belong to other plugins and can fail.
    }
    return oneLine(if (text == null || (text.isBlank() && !canBeBlank)) value else text)
}

/** Returns null if there are no components with text, e.g. because they are custom-painted. */
private fun textIn(component: Component): String? {
    val text = when (component) {
        is JLabel                 -> component.text
        is SimpleColoredComponent -> component.getCharSequence(false).toString()
        is JTextComponent         -> component.text
        is AbstractButton         -> component.text?.ifEmpty { null } // E.g. checkbox for a boolean value.
        else                      -> null
    }
    val children = if (component is Container) component.components.filter { it.isVisible }.map { textIn(it) } else emptyList()
    val texts = (listOf(text?.let { oneLine(it) }) + children).filterNotNull().ifEmpty { return null }
    return texts.filter { it.isNotBlank() }.joinToString(" ")
}

private fun clickableText(component: Component): String {
    val state = stateOf(component)
    return "${roleOf(component)} '${oneLine(nameOf(component))}'" + if (state.isEmpty()) "" else " [$state]"
}

private fun selected(isSelected: Boolean) = if (isSelected) " [selected]" else ""

private fun oneLine(value: Any?, maxLength: Int = 200): String {
    val text = value?.toString() ?: ""
    val plainText = if (text.startsWith("<html", ignoreCase = true)) StringUtil.removeHtmlTags(text) else text
    return plainText.replace('\n', ' ').trim().take(maxLength)
}
