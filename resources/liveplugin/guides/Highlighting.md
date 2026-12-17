# Highlights, icons and hints in the editor

How to highlight text, show icons next to line numbers, and show extra text which isn't in the file.
The examples are in Kotlin. They were run in IntelliJ IDEA 2026.3.


## Quick version

Highlights all places with the selected text. Press `Escape` to remove the highlights.

```kotlin
// example: quick
import com.intellij.codeInsight.highlighting.HighlightManager
import com.intellij.openapi.editor.colors.EditorColors
import liveplugin.editor
import liveplugin.registerAction

registerAction(id = "Highlight Selected Text") { event ->
    val project = event.project ?: return@registerAction
    val editor = event.editor ?: return@registerAction
    val text = editor.selectionModel.selectedText ?: return@registerAction

    Regex.fromLiteral(text).findAll(editor.document.charsSequence).forEach { match ->
        HighlightManager.getInstance(project).addOccurrenceHighlight(
            editor, match.range.first, match.range.last + 1,
            EditorColors.SEARCH_RESULT_ATTRIBUTES, HighlightManager.HIDE_BY_ESCAPE, null
        )
    }
}
```


## What to use

| To show | Use |
|---|---|
| something in all files, always up to date | [annotator](#annotators) |
| a problem in the code with a fix | [inspection](Inspections.md) |
| temporary highlights, until `Escape` or typing | `HighlightManager`, as above |
| highlights and icons which you add and remove yourself | [markup model](#markup-model) |
| text, bars, menu items or other icons next to line numbers | [editor gutter](Gutter.md) |
| extra text inside, after or between lines | [inlays](#inlays) |
| a message at the caret or above the file | [hint or banner](Messages.md) |

**Start with an annotator if what you show depends on the content of the file.** The IDE runs it again after each change, for each open file.
With the markup model and inlays you have to do this yourself.


## Annotators

An annotator is called for each element of the file, see the [example](#icons-for-colours). It can add:

```kotlin
holder.newAnnotation(HighlightSeverity.WARNING, "Message in the tooltip").range(element).create()

holder.newSilentAnnotation(HighlightSeverity.INFORMATION) // No message
    .range(element)
    .textAttributes(EditorColors.SEARCH_RESULT_ATTRIBUTES)
    .gutterIconRenderer(renderer)
    .create()
```

- Register it with `LanguageAnnotators.INSTANCE.addExplicitExtension(language, annotator, pluginDisposable)`.
  Use `Language.ANY` for all languages, or e.g. `KotlinLanguage.INSTANCE`.
- **Don't use functions or variables of the script in the annotator.** The IDE creates its own copies of the class,
  and they have no access to the script. It fails with `NullPointerException: ... because "this.this$0" is null`.
  Put everything the annotator needs inside of its class. Imported functions and other classes are fine.
  For the same reason, the class can't have constructor parameters.
- **Files which are already open aren't checked again** after the plugin is run, until you change them.
  Call `DaemonCodeAnalyzer.getInstance(project).restart("reason")` as in the example.
- **Highlights and icons stay after the plugin is unloaded**, and running it again adds the same ones twice.
  `restart` doesn't remove them. Call `FileContentUtil.reparseOpenedFiles()` when the plugin is unloaded.
- With several open projects, the IDE only updates files in the active window. The others are updated when you switch to them.
- The annotation must be inside of the element for which the annotator is called.
- It's called very often, so make it quick: check the type or the text of the element first, and don't search in other files.
- Add `DumbAware` if it doesn't need indexes, so that it also works while the IDE is indexing.


## Markup model

```kotlin
val highlighter = editor.markupModel.addRangeHighlighter(
    EditorColors.SEARCH_RESULT_ATTRIBUTES, startOffset, endOffset,
    HighlighterLayer.SELECTION - 1, HighlighterTargetArea.EXACT_RANGE
)
editor.markupModel.addLineHighlighter(CodeInsightColors.WARNINGS_ATTRIBUTES, line, HighlighterLayer.WARNING)
editor.markupModel.removeHighlighter(highlighter)
```

- **Choose where it's visible:** `editor.markupModel` is for one editor. If the file is split, the other half doesn't have the highlight. See [Editor splits](Splits.md).
  `DocumentMarkupModel.forDocument(document, project, true)` is for all editors with the file.
- Highlighters move with the text. If you type inside, they grow. If you type at the end, they don't,
  unless `isGreedyToRight = true`.
- **They become invalid if their text is deleted**, or the whole text is replaced, e.g. with `document.setText`.
  Check `highlighter.isValid` before using the offsets.
- Wrong offsets or lines throw an exception.
- Layers decide which highlight wins if there are several in the same place. Bigger numbers win.
- `HighlighterTargetArea.LINES_IN_RANGE` highlights whole lines.
- Other things which you can change: `highlighter.gutterIconRenderer`, `highlighter.errorStripeTooltip`,
  and `highlighter.setErrorStripeMarkColor(color)` for a mark next to the scrollbar.
- **Remove them when the plugin is unloaded**, otherwise they stay in the editor: `pluginDisposable.whenDisposed { ... }`.

### Colours

- Prefer existing colours, e.g. from `EditorColors`, `CodeInsightColors` or `DefaultLanguageHighlighterColors`.
  They follow the theme.
- For your own colours use `JBColor(lightThemeColor, darkThemeColor)`:
  `TextAttributes(textColor, backgroundColor, effectColor, EffectType.WAVE_UNDERSCORE, Font.PLAIN)`. Null means no change.


## Inlays

Inlays look like text, but aren't in the file, e.g. parameter hints.

```kotlin
editor.inlayModel.addInlineElement(offset, HintRenderer("inside of a line"))
editor.inlayModel.addAfterLineEndElement(offset, true, HintRenderer("after a line"))
editor.inlayModel.addBlockElement(offset, false, true, 0, HintRenderer("above a line"))
```

- `HintRenderer` draws text like parameter hints. To show images, buttons or another editor,
  see [images, components and editors inside the editor](Inlays.md).
- They are only in one editor, like `editor.markupModel`, and **must be added on the UI thread**.
- Remove with `Disposer.dispose(inlay)`. It's fine to do it twice or after the editor is closed.
- To change the text, set `renderer.text` and call `inlay.update()`.
- The functions return null if the inlay can't be added.
- They move with the text, and are disposed if the text around them is deleted.


## Which editors

- `EditorFactory.getInstance().allEditors` has all existing editors, and `EditorFactoryListener` tells about new ones.
- **They include consoles, diffs, and text fields in dialogs.** For usual files, check `editor.editorKind == EditorKind.MAIN_EDITOR`.
- For the caret or typing in any editor use `EditorFactory.getInstance().eventMulticaster`,
  see [listeners and cleanup](Listeners.md).


## Examples

### Icons for colours

Shows the colour next to the line number for text like `#FF8800` in all languages.

```kotlin
// example: colours
import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.lang.Language
import com.intellij.lang.LanguageAnnotators
import com.intellij.lang.annotation.AnnotationHolder
import com.intellij.lang.annotation.Annotator
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.editor.markup.GutterIconRenderer
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import com.intellij.util.FileContentUtil
import com.intellij.util.ui.ColorIcon
import liveplugin.whenDisposed
import java.awt.Color

// It's a data class because the IDE uses equals() to find out if the icon has changed.
data class ColourRenderer(val colour: String) : GutterIconRenderer() {
    override fun getIcon() = ColorIcon(12, Color.decode(colour))
    override fun getTooltipText() = colour
}

class ColourAnnotator : Annotator, DumbAware {
    private val colourRegex = Regex("#[0-9a-fA-F]{6}\\b") // Must be inside of the class.

    override fun annotate(element: PsiElement, holder: AnnotationHolder) {
        if (element.firstChild != null) return // Only look at the smallest elements to avoid duplicates.
        colourRegex.findAll(element.text).forEach { match ->
            holder.newSilentAnnotation(HighlightSeverity.INFORMATION)
                .range(TextRange.from(element.textRange.startOffset + match.range.first, match.value.length))
                .gutterIconRenderer(ColourRenderer(match.value))
                .create()
        }
    }
}

LanguageAnnotators.INSTANCE.addExplicitExtension(Language.ANY, ColourAnnotator(), pluginDisposable)
ProjectManager.getInstance().openProjects.forEach { DaemonCodeAnalyzer.getInstance(it).restart("Colour annotator") }
pluginDisposable.whenDisposed { FileContentUtil.reparseOpenedFiles() } // Removes the icons.
```

To do something on click, override `getClickAction()` in the renderer. Then also override `isNavigateAction()` to return `true`,
so that the mouse cursor changes to a hand.

### Hint at the caret line

If there is a Unix time in the current line, e.g. `1765650000`, shows the date after the end of the line.

```kotlin
// example: time
import com.intellij.codeInsight.daemon.impl.HintRenderer
import com.intellij.openapi.Disposable
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.editor.event.CaretEvent
import com.intellij.openapi.editor.event.CaretListener
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.TextRange
import liveplugin.whenDisposed
import java.time.Instant

val timeRegex = Regex("\\b1\\d{9}\\b")
var inlay: Disposable? = null

fun removeInlay() {
    inlay?.let { Disposer.dispose(it) }
    inlay = null
}

EditorFactory.getInstance().eventMulticaster.addCaretListener(object : CaretListener {
    override fun caretPositionChanged(event: CaretEvent) {
        val editor = event.editor
        if (editor.editorKind != EditorKind.MAIN_EDITOR) return
        removeInlay()

        val line = event.newPosition.line
        if (line >= editor.document.lineCount) return
        val lineEnd = editor.document.getLineEndOffset(line)
        val lineText = editor.document.getText(TextRange(editor.document.getLineStartOffset(line), lineEnd))
        val time = timeRegex.find(lineText)?.value ?: return
        inlay = editor.inlayModel.addAfterLineEndElement(lineEnd, true, HintRenderer(Instant.ofEpochSecond(time.toLong()).toString()))
    }
}, pluginDisposable)

pluginDisposable.whenDisposed { removeInlay() }
```


## See also

- [Annotator](https://plugins.jetbrains.com/docs/intellij/annotator.html) and
  [inlay hints](https://plugins.jetbrains.com/docs/intellij/inlay-hints.html) in IntelliJ Platform SDK docs
- [Inspections and intentions](Inspections.md), [listeners and cleanup](Listeners.md),
  [messages and input](Messages.md) in live plugins
