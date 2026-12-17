# Editor gutter in live plugins

The gutter is the area on the left of the editor with line numbers, icons and breakpoints.
This guide is about adding your own icons, text, coloured bars and menu items to it, and changing line numbers.
The examples are in Kotlin. They were run in IntelliJ IDEA 2026.3.


## Quick version

Adds "Copy File and Line" to the menu which is shown after right-click on a line number:

```kotlin
// example: menu
import com.intellij.openapi.editor.ex.EditorGutterComponentEx
import com.intellij.openapi.ide.CopyPasteManager
import liveplugin.editor
import liveplugin.registerAction
import java.awt.datatransfer.StringSelection

registerAction(id = "Copy File and Line", actionGroupId = "EditorGutterPopupMenu") { event ->
    val editor = event.editor ?: return@registerAction
    // The line which was clicked. It can be different from the line with the caret.
    val line = event.dataContext.getData(EditorGutterComponentEx.LOGICAL_LINE_AT_CURSOR) ?: editor.caretModel.logicalPosition.line
    CopyPasteManager.getInstance().setContents(StringSelection("${editor.virtualFile?.name}:${line + 1}"))
}
```


## What to use

| To do                                                   | Use                                                                    |
|---------------------------------------------------------|------------------------------------------------------------------------|
| add an item to the right-click menu                     | `registerAction` with `actionGroupId = "EditorGutterPopupMenu"`        |
| add or remove an icon when you want                     | `highlighter.gutterIconRenderer`, see [the example](#icon-with-a-menu) |
| show icons which depend on the content of files         | [line markers](#icons-for-the-content-of-files) or an [annotator](Highlighting.md#annotators) |
| show text for each line, like "Annotate with Git Blame" | `editor.gutter.registerTextAnnotation`, see [the example](#column-with-text) |
| draw a bar next to lines, like for changed lines        | `highlighter.lineMarkerRenderer`, see [the example](#coloured-bars)    |
| change line numbers                                     | `editor.gutter.setLineNumberConverter`, see [the example](#line-numbers) |
| react to clicks anywhere in the gutter                  | `EditorMouseListener` and check `event.area`                           |
| add run buttons                                         | `RunLineMarkerContributor`                                             |

Line numbers in this API start from 0, except for `LineNumberConverter`, where they start from 1.


## Examples

### Icon with a menu

Adds a note to the current line. Click on the icon to read it, right-click to remove it.

```kotlin
// example: icon
import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.editor.impl.DocumentMarkupModel
import com.intellij.openapi.editor.markup.GutterIconRenderer
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.ui.Messages
import liveplugin.editor
import liveplugin.registerAction
import liveplugin.runOnEdt
import liveplugin.show
import liveplugin.whenDisposed

class NoteIcon(val note: String, val onRemove: () -> Unit) : GutterIconRenderer(), DumbAware {
    override fun getIcon() = AllIcons.General.Balloon
    override fun getTooltipText() = note
    override fun isNavigateAction() = true // Changes the mouse cursor to a hand.
    override fun getAlignment() = Alignment.LEFT

    override fun getClickAction() = object : AnAction() {
        override fun actionPerformed(event: AnActionEvent) { show(note) }
    }
    override fun getPopupMenuActions() = DefaultActionGroup(object : AnAction("Remove Note") {
        override fun actionPerformed(event: AnActionEvent) = onRemove()
    })

    override fun equals(other: Any?) = other is NoteIcon && other.note == note
    override fun hashCode() = note.hashCode()
}

val notes = mutableListOf<RangeHighlighter>()

registerAction(id = "Add Note to Line") { event ->
    val project = event.project ?: return@registerAction
    val editor = event.editor ?: return@registerAction
    val line = editor.caretModel.logicalPosition.line
    val text = Messages.showInputDialog(project, "Note:", "Add Note", null) ?: return@registerAction

    // This is for all editors with the file. For one editor use editor.markupModel.
    val markupModel = DocumentMarkupModel.forDocument(editor.document, project, true)
    val highlighter = markupModel.addLineHighlighter(null, line, HighlighterLayer.LAST)
    highlighter.gutterIconRenderer = NoteIcon(text, onRemove = { highlighter.dispose() })
    notes.add(highlighter)
}
pluginDisposable.whenDisposed { runOnEdt { notes.forEach { it.dispose() } } }
```

The icon moves with its line. Notes aren't saved, see [Keeping data](KeepingData.md) if you need this.

### Column with text

In a log file, shows the time since the previous line. Long pauses are red. Click on the time to select the line.
Run the action again to hide the column.

```kotlin
// example: text
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.EditorGutterAction
import com.intellij.openapi.editor.TextAnnotationGutterProvider
import com.intellij.openapi.editor.colors.ColorKey
import com.intellij.openapi.editor.colors.EditorColors
import com.intellij.openapi.editor.colors.EditorFontType
import com.intellij.openapi.util.TextRange
import com.intellij.ui.JBColor
import liveplugin.editor
import liveplugin.registerAction
import liveplugin.runOnEdt
import liveplugin.whenDisposed
import java.awt.Color
import java.awt.Cursor
import java.time.Duration
import java.time.LocalTime

class LogTimes : TextAnnotationGutterProvider {
    private val timeRegex = Regex("\\d\\d:\\d\\d:\\d\\d")
    private val longPause = ColorKey.createColorKey("LOG_LONG_PAUSE", JBColor.RED)

    // Called each time when the line is painted, so it must be fast.
    override fun getLineText(line: Int, editor: Editor) = secondsBefore(line, editor)?.let { "+$it s" }
    override fun getToolTip(line: Int, editor: Editor) = "Time since the previous line"
    override fun getColor(line: Int, editor: Editor): ColorKey =
        if ((secondsBefore(line, editor) ?: 0) >= 10) longPause else EditorColors.ANNOTATIONS_COLOR
    override fun getStyle(line: Int, editor: Editor) = EditorFontType.PLAIN
    override fun getBgColor(line: Int, editor: Editor): Color? = null
    override fun getPopupActions(line: Int, editor: Editor): List<AnAction> = emptyList()
    override fun gutterClosed() {}

    private fun secondsBefore(line: Int, editor: Editor): Long? {
        val previous = timeAt(line - 1, editor) ?: return null
        val current = timeAt(line, editor) ?: return null
        return Duration.between(previous, current).seconds
    }

    private fun timeAt(line: Int, editor: Editor): LocalTime? {
        val document = editor.document
        if (line !in 0 until document.lineCount) return null
        val start = document.getLineStartOffset(line)
        val text = document.getText(TextRange(start, minOf(start + 40, document.getLineEndOffset(line))))
        return timeRegex.find(text)?.let { runCatching { LocalTime.parse(it.value) }.getOrNull() }
    }
}

class SelectLine(val editor: Editor) : EditorGutterAction {
    override fun getCursor(line: Int): Cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
    override fun doAction(line: Int) {
        if (line !in 0 until editor.document.lineCount) return
        editor.selectionModel.setSelection(editor.document.getLineStartOffset(line), editor.document.getLineEndOffset(line))
    }
}

fun hideTimes(editor: Editor): Boolean {
    val shown = editor.gutter.textAnnotations.filter { it is LogTimes }
    editor.gutter.closeTextAnnotations(shown)
    return shown.isNotEmpty()
}

registerAction(id = "Show Log Times") { event ->
    val editor = event.editor ?: return@registerAction
    val wasShown = hideTimes(editor)
    if (!wasShown) editor.gutter.registerTextAnnotation(LogTimes(), SelectLine(editor))
}
pluginDisposable.whenDisposed { runOnEdt { EditorFactory.getInstance().allEditors.forEach { hideTimes(it) } } }
```

- The user can also close the column with `Close Annotations` in its right-click menu. Then `gutterClosed()` is called.
- **Don't return `null` from `getColor`.** Then the line has the colour of the line above.
- Don't use `editor.gutter.closeAllAnnotations()`, because it also closes columns of other plugins, e.g. `Annotate with Git Blame`.

### Coloured bars

Marks the selected lines with a bar, e.g. the code which you have already read. Click on the bar to remove it.

```kotlin
// example: bar
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.markup.ActiveGutterRenderer
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.editor.markup.LineMarkerRendererEx
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.ui.JBColor
import com.intellij.util.ui.JBUI
import liveplugin.editor
import liveplugin.registerAction
import liveplugin.runOnEdt
import liveplugin.whenDisposed
import java.awt.Graphics
import java.awt.Rectangle
import java.awt.event.MouseEvent

class Bar(val onClick: () -> Unit) : LineMarkerRendererEx, ActiveGutterRenderer {
    override fun getPosition() = LineMarkerRendererEx.Position.LEFT
    override fun getTooltipText() = "Click to remove"

    override fun paint(editor: Editor, g: Graphics, r: Rectangle) {
        g.color = JBColor(0x6AAB73, 0x549159)
        g.fillRect(r.x, r.y, JBUI.scale(4), r.height)
    }

    override fun canDoAction(editor: Editor, e: MouseEvent) = true
    override fun doAction(editor: Editor, e: MouseEvent) {
        e.consume()
        onClick()
    }
}

val bars = mutableListOf<RangeHighlighter>()

registerAction(id = "Mark Lines") { event ->
    val editor = event.editor ?: return@registerAction
    val highlighter = editor.markupModel.addRangeHighlighter(
        null, editor.selectionModel.selectionStart, editor.selectionModel.selectionEnd,
        HighlighterLayer.LAST, HighlighterTargetArea.LINES_IN_RANGE
    )
    highlighter.lineMarkerRenderer = Bar(onClick = { highlighter.dispose() })
    bars.add(highlighter)
    editor.selectionModel.removeSelection()
}
pluginDisposable.whenDisposed { runOnEdt { bars.forEach { it.dispose() } } }
```

`Position.LEFT` is on the left of the icons, `RIGHT` is on the right, and `CUSTOM` is the whole gutter.

### Line numbers

Shows only the number of the current line and every 5th line:

```kotlin
// example: numbers
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.editor.LineNumberConverter
import com.intellij.openapi.editor.event.EditorFactoryEvent
import com.intellij.openapi.editor.event.EditorFactoryListener
import liveplugin.runOnEdt
import liveplugin.whenDisposed

class EveryFifth : LineNumberConverter {
    override fun convert(editor: Editor, lineNumber: Int): Int? {
        val currentLine = editor.caretModel.logicalPosition.line + 1
        return if (lineNumber % 5 == 0 || lineNumber == currentLine) lineNumber else null
    }
    override fun getMaxLineNumber(editor: Editor) = editor.document.lineCount // For the width of the column.
    override fun shouldRepaintOnCaretMovement() = true
}

fun mainEditors() = EditorFactory.getInstance().allEditors.filter { it.editorKind == EditorKind.MAIN_EDITOR }

runOnEdt { mainEditors().forEach { it.gutter.setLineNumberConverter(EveryFifth()) } }

EditorFactory.getInstance().addEditorFactoryListener(object : EditorFactoryListener {
    override fun editorCreated(event: EditorFactoryEvent) {
        val editor = event.editor
        if (editor.editorKind == EditorKind.MAIN_EDITOR) editor.gutter.setLineNumberConverter(EveryFifth())
    }
}, pluginDisposable)

pluginDisposable.whenDisposed { runOnEdt { mainEditors().forEach { it.gutter.setLineNumberConverter(null) } } }
```

- To show text instead of a number, also override `convertLineNumberToString` and `getMaxLineNumberString`.
- `setLineNumberConverter` has the second parameter for one more column with numbers.

### Icons for the content of files

Shows an icon next to ticket numbers like `ABC-123` in all files. Click on it to open the ticket in the browser.

```kotlin
// example: markers
import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.codeInsight.daemon.LineMarkerInfo
import com.intellij.codeInsight.daemon.LineMarkerProvider
import com.intellij.codeInsight.daemon.LineMarkerProviders
import com.intellij.icons.AllIcons
import com.intellij.lang.Language
import com.intellij.openapi.editor.markup.GutterIconRenderer
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import liveplugin.openInBrowser
import liveplugin.whenDisposed

class TicketMarkers(private val url: String) : LineMarkerProvider, DumbAware {
    private val ticketRegex = Regex("\\b[A-Z]{2,6}-\\d+\\b")

    override fun getLineMarkerInfo(element: PsiElement) = null

    override fun collectSlowLineMarkers(elements: List<PsiElement>, result: MutableCollection<in LineMarkerInfo<*>>) {
        elements.filter { it.firstChild == null }.forEach { element -> // Only the smallest elements to avoid duplicates.
            ticketRegex.findAll(element.text).forEach { match ->
                val ticket = match.value
                result.add(LineMarkerInfo(
                    element,
                    TextRange.from(element.textRange.startOffset + match.range.first, ticket.length),
                    AllIcons.General.Web,
                    { "Open $ticket" },
                    { _, _ -> openInBrowser("$url/$ticket") },
                    GutterIconRenderer.Alignment.LEFT,
                    { "Open $ticket" }
                ))
            }
        }
    }
}

fun updateOpenFiles() =
    ProjectManager.getInstance().openProjects.forEach { DaemonCodeAnalyzer.getInstance(it).restart("Ticket markers") }

LineMarkerProviders.getInstance().addExplicitExtension(Language.ANY, TicketMarkers("https://example.com/browse"), pluginDisposable)
updateOpenFiles()
pluginDisposable.whenDisposed { updateOpenFiles() }
```

- Several icons on one line are fine. The IDE puts them next to each other.
- For icons which are found without slow work, you can return one from `getLineMarkerInfo` instead. They are shown sooner.
- There are no icons if code analysis is off for the file, e.g. for Kotlin files outside of source folders.
- The difference from an [annotator](Highlighting.md#annotators): line markers are only icons,
  but the class can have constructor parameters, and icons are removed after the plugin is unloaded.


## Good to know

- **Change the gutter on the UI thread.** Plugins start and stop on other threads, so use `runOnEdt` as in the examples.
- **Remove everything when the plugin is unloaded**, otherwise icons, bars and columns stay in open editors and run the old code.
- **Only the editor or all editors:** icons and bars can be added for one editor or for all editors with the file,
  see [Markup model](Highlighting.md#markup-model). Text columns and line numbers are always for one editor.
- **Override `equals` and `hashCode` in `GutterIconRenderer`**, so that the IDE doesn't redraw icons which haven't changed.
- **Add `DumbAware` to icons** which don't need indexes, so that they work while the IDE is indexing.
- **There are editors in consoles, diffs and dialogs too.** Check `editor.editorKind` if you change all editors.
- **Leave space for code.** Each column makes the gutter wider, so let users hide it.


## See also

- [Highlights, icons and hints in the editor](Highlighting.md)
- [Editor splits](Splits.md)
- [Run configurations](RunConfigurations.md)
- [Line marker provider](https://plugins.jetbrains.com/docs/intellij/line-marker-provider.html) in IntelliJ Platform SDK docs
- `EditorGutter.java`, `GutterIconRenderer.java` and `LineMarkerProvider.java` in the IntelliJ source code
