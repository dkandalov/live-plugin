# Images, components and editors inside the editor in live plugins

Inlays are things shown in the editor which aren't in the text of the file, e.g. parameter hints.
They can also show images, buttons, sliders and even another editor.
This guide is about inlays which you draw yourself and inlays with UI components.
For inlays with text, see [highlights, icons and hints in the editor](Highlighting.md#inlays).
The examples are in Kotlin. They were run in IntelliJ IDEA 2026.3.


## Quick version

Shows the image which is mentioned in the current line, e.g. `![Screenshot](images/screenshot.png)`.
Click on the image to make it bigger or smaller. Run the action again to hide it:

```kotlin
// example: image
import com.intellij.codeInsight.hints.presentation.InputHandler
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorCustomElementRenderer
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.TextRange
import liveplugin.editor
import liveplugin.registerAction
import liveplugin.runOnEdt
import liveplugin.show
import liveplugin.whenDisposed
import java.awt.Graphics2D
import java.awt.Image
import java.awt.Point
import java.awt.RenderingHints
import java.awt.event.MouseEvent
import java.awt.geom.Rectangle2D
import javax.imageio.ImageIO

class ImageRenderer(val image: Image, val imageWidth: Int, val imageHeight: Int) : EditorCustomElementRenderer, InputHandler {
    var inlay: Inlay<*>? = null
    var maxHeight = 150

    val scale get() = minOf(1.0, maxHeight.toDouble() / imageHeight)

    override fun calcWidthInPixels(inlay: Inlay<*>) = (imageWidth * scale).toInt().coerceAtLeast(1)
    override fun calcHeightInPixels(inlay: Inlay<*>) = (imageHeight * scale).toInt().coerceAtLeast(1)

    override fun paint(inlay: Inlay<*>, g: Graphics2D, targetRegion: Rectangle2D, textAttributes: TextAttributes) {
        val g2 = g.create() as Graphics2D
        g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
        g2.drawImage(image, targetRegion.x.toInt(), targetRegion.y.toInt(), inlay.widthInPixels, inlay.heightInPixels, null)
        g2.dispose()
    }

    override fun mouseClicked(event: MouseEvent, translated: Point) {
        maxHeight = if (maxHeight == 150) 600 else 150
        inlay?.update() // Calculates the size again and repaints.
    }
}

fun imagesIn(editor: Editor, from: Int = 0, to: Int = editor.document.textLength) =
    editor.inlayModel.getBlockElementsInRange(from, to, ImageRenderer::class.java)

registerAction(id = "Show or Hide Image", keyStroke = "ctrl alt shift I", actionGroupId = "EditorPopupMenu") { event ->
    val editor = event.editor ?: return@registerAction
    val line = editor.caretModel.logicalPosition.line
    val lineStart = editor.document.getLineStartOffset(line)
    val lineEnd = editor.document.getLineEndOffset(line)

    val shown = imagesIn(editor, lineStart, lineEnd)
    if (shown.isNotEmpty()) {
        shown.forEach { Disposer.dispose(it) }
        return@registerAction
    }

    val path = Regex("""[^\s"'()<>]+\.(png|jpe?g|gif)""", RegexOption.IGNORE_CASE)
        .find(editor.document.getText(TextRange(lineStart, lineEnd)))?.value
    val file = path?.let { editor.virtualFile?.parent?.findFileByRelativePath(it) }
    val image = file?.inputStream?.use { ImageIO.read(it) }
    if (image == null) {
        show("No image found in the current line")
        return@registerAction
    }
    val renderer = ImageRenderer(image, image.width, image.height)
    renderer.inlay = editor.inlayModel.addBlockElement(lineEnd, true, false, 0, renderer)
}

pluginDisposable.whenDisposed {
    runOnEdt { EditorFactory.getInstance().allEditors.forEach { editor -> imagesIn(editor).forEach { Disposer.dispose(it) } } }
}
```


## What to use

| To show                                  | Use                                                                           |
|------------------------------------------|-------------------------------------------------------------------------------|
| text like a parameter hint               | `HintRenderer`, see [inlays](Highlighting.md#inlays)                          |
| an image or your own drawing             | `EditorCustomElementRenderer`                                                 |
| a button, slider or other UI component   | `editor.addComponentInlay()`, see [the example](#slider-for-a-number)         |
| another editor, in 2026.3 or later       | `editor.addEmbeddedEditorInlay()`, see [the example](#declaration-in-a-nested-editor) |
| another editor, in earlier versions      | `editor.addComponentInlay()`, see [the example](#nested-editor-in-earlier-versions)   |

Where drawings can be shown:

| Place               | Use                                        | Size                          |
|---------------------|--------------------------------------------|-------------------------------|
| between characters  | `editor.inlayModel.addInlineElement`       | any width, height of the line |
| after the line      | `editor.inlayModel.addAfterLineEndElement` | any width, height of the line |
| above or below the line | `editor.inlayModel.addBlockElement`    | any                           |

UI components can only be above or below a line.


## Examples

### Bars for percents

Draws a small bar after each `42%` in the current file. Run the action again to hide them.

```kotlin
// example: percents
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorCustomElementRenderer
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.util.Disposer
import com.intellij.ui.JBColor
import com.intellij.util.ui.JBUI
import liveplugin.editor
import liveplugin.registerAction
import liveplugin.runOnEdt
import liveplugin.whenDisposed
import java.awt.Graphics2D
import java.awt.geom.Rectangle2D

class PercentBar(val percent: Int) : EditorCustomElementRenderer {
    override fun calcWidthInPixels(inlay: Inlay<*>) = JBUI.scale(60)

    override fun paint(inlay: Inlay<*>, g: Graphics2D, targetRegion: Rectangle2D, textAttributes: TextAttributes) {
        val gap = JBUI.scale(5).toDouble()
        val width = targetRegion.width - gap * 2
        val height = targetRegion.height - gap * 2
        g.color = JBColor.border()
        g.fill(Rectangle2D.Double(targetRegion.x + gap, targetRegion.y + gap, width, height))
        g.color = JBColor.BLUE
        g.fill(Rectangle2D.Double(targetRegion.x + gap, targetRegion.y + gap, width * percent / 100, height))
    }
}

fun barsIn(editor: Editor) =
    editor.inlayModel.getInlineElementsInRange(0, editor.document.textLength, PercentBar::class.java)

registerAction(id = "Show or Hide Percent Bars", actionGroupId = "EditorPopupMenu") { event ->
    val editor = event.editor ?: return@registerAction
    val shown = barsIn(editor)
    if (shown.isNotEmpty()) {
        shown.forEach { Disposer.dispose(it) }
    } else {
        Regex("""\b(\d{1,2}|100)%""").findAll(editor.document.text).forEach {
            editor.inlayModel.addInlineElement(it.range.last + 1, true, PercentBar(it.groupValues[1].toInt()))
        }
    }
}

pluginDisposable.whenDisposed {
    runOnEdt { EditorFactory.getInstance().allEditors.forEach { editor -> barsIn(editor).forEach { Disposer.dispose(it) } } }
}
```

### Slider for a number

Shows a slider under the line. Moving it changes the number at the caret.
All changes made with one slider are undone together.

```kotlin
// example: slider
import com.intellij.openapi.Disposable
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.ComponentInlayAlignment
import com.intellij.openapi.editor.InlayProperties
import com.intellij.openapi.editor.addComponentInlay
import com.intellij.openapi.util.Disposer
import liveplugin.editor
import liveplugin.registerAction
import liveplugin.runOnEdt
import liveplugin.show
import liveplugin.whenDisposed
import java.awt.Cursor
import java.awt.FlowLayout
import javax.swing.JButton
import javax.swing.JPanel
import javax.swing.JSlider

val sliders = mutableSetOf<Disposable>()

registerAction(id = "Change Number with Slider", actionGroupId = "EditorPopupMenu") { event ->
    val project = event.project ?: return@registerAction
    val editor = event.editor ?: return@registerAction
    val document = editor.document
    val caret = editor.caretModel.offset
    val match = Regex("""\d{1,6}""").findAll(document.charsSequence).find { caret in it.range.first..it.range.last + 1 }
    if (match == null) {
        show("No number at the caret")
        return@registerAction
    }
    val number = match.value.toInt()
    // Moves when the text before it is changed.
    val marker = document.createRangeMarker(match.range.first, match.range.last + 1)

    val slider = JSlider(0, maxOf(100, number * 2), number)
    val closeButton = JButton("Close")
    val panel = JPanel(FlowLayout(FlowLayout.LEFT))
    panel.cursor = Cursor.getDefaultCursor() // Otherwise it's the text cursor of the editor.
    panel.isOpaque = false
    panel.add(slider)
    panel.add(closeButton)

    val properties = InlayProperties().showAbove(false).relatesToPrecedingText(true)
    val inlay = editor.addComponentInlay(marker.endOffset, properties, panel, ComponentInlayAlignment.FIT_VIEWPORT_WIDTH)
        ?: return@registerAction
    sliders.add(inlay)
    inlay.whenDisposed {
        sliders.remove(inlay)
        marker.dispose()
    }

    slider.addChangeListener {
        if (marker.isValid) {
            // Commands with the same group are undone together.
            WriteCommandAction.runWriteCommandAction(project, "Change Number", inlay.toString(), {
                document.replaceString(marker.startOffset, marker.endOffset, slider.value.toString())
            })
        }
    }
    closeButton.addActionListener { Disposer.dispose(inlay) }
}

pluginDisposable.whenDisposed { runOnEdt { sliders.toList().forEach { Disposer.dispose(it) } } }
```

### Declaration in a nested editor

Shows the declaration of the function, class or variable at the caret in an editor under the line.
You can edit the code there. It's the same document, so other tabs with the file are updated too.
Press Escape or click on the cross to close it.

```kotlin
// example: peek
import com.intellij.openapi.Disposable
import com.intellij.openapi.editor.ScrollType
import com.intellij.openapi.editor.inlay.addEmbeddedEditorInlay
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.util.Disposer
import com.intellij.util.ui.JBUI
import liveplugin.editor
import liveplugin.psiFile
import liveplugin.registerAction
import liveplugin.runLaterOnEdt
import liveplugin.runOnEdt
import liveplugin.show
import liveplugin.whenDisposed

val nestedEditors = mutableSetOf<Disposable>()

registerAction(id = "Show Declaration Here", actionGroupId = "EditorPopupMenu") { event ->
    val editor = event.editor ?: return@registerAction
    val declaration = event.psiFile?.findReferenceAt(editor.caretModel.offset)?.resolve()?.navigationElement
    val file = declaration?.containingFile?.virtualFile
    val document = file?.let { FileDocumentManager.getInstance().getDocument(it) }
    if (declaration == null || document == null) {
        show("No declaration found")
        return@registerAction
    }

    val lineEnd = editor.document.getLineEndOffset(editor.caretModel.logicalPosition.line)
    val inlay = editor.addEmbeddedEditorInlay(lineEnd) {
        val nestedEditor = editor(document, file, viewer = !file.isWritable)
        nestedEditor.caretModel.moveToOffset(declaration.textOffset)
        header() // File name and the close button.
        style {
            minimumSize = JBUI.size(200, 100)
            preferredSize = JBUI.size(600, 200)
        }
    } ?: return@registerAction
    nestedEditors.add(inlay)
    inlay.whenDisposed { nestedEditors.remove(inlay) }

    // Later, because the nested editor doesn't have a size yet.
    runLaterOnEdt { inlay.embeddedEditor?.scrollingModel?.scrollToCaret(ScrollType.CENTER) }
}

pluginDisposable.whenDisposed { runOnEdt { nestedEditors.toList().forEach { Disposer.dispose(it) } } }
```

### Nested editor in earlier versions

Shows an editor with notes under the line. The notes are only kept until the plugin is unloaded.

```kotlin
// example: notes
import com.intellij.openapi.Disposable
import com.intellij.openapi.editor.ComponentInlayAlignment
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.InlayProperties
import com.intellij.openapi.editor.addComponentInlay
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.util.Disposer
import com.intellij.util.ui.JBUI
import liveplugin.editor
import liveplugin.registerAction
import liveplugin.runOnEdt
import liveplugin.whenDisposed
import java.awt.BorderLayout
import javax.swing.JPanel

var notesInlay: Disposable? = null
val notes = EditorFactory.getInstance().createDocument("# Notes\n")

registerAction(id = "Show or Hide Notes", actionGroupId = "EditorPopupMenu") { event ->
    val editor = event.editor ?: return@registerAction
    if (notesInlay != null) {
        Disposer.dispose(notesInlay!!)
        return@registerAction
    }
    // The file type is for highlighting.
    val fileType = FileTypeManager.getInstance().getFileTypeByExtension("md")
    val nestedEditor = EditorFactory.getInstance().createEditor(notes, event.project, fileType, false)
    nestedEditor.settings.isLineNumbersShown = false
    nestedEditor.settings.additionalLinesCount = 0

    val panel = JPanel(BorderLayout())
    panel.border = JBUI.Borders.customLine(JBUI.CurrentTheme.Separator.color())
    panel.preferredSize = JBUI.size(400, 100)
    panel.minimumSize = JBUI.size(200, 100)
    panel.add(nestedEditor.component)

    val lineEnd = editor.document.getLineEndOffset(editor.caretModel.logicalPosition.line)
    val properties = InlayProperties().showAbove(false).relatesToPrecedingText(true)
    val inlay = editor.addComponentInlay(lineEnd, properties, panel, ComponentInlayAlignment.FIT_VIEWPORT_WIDTH)
    if (inlay == null) {
        EditorFactory.getInstance().releaseEditor(nestedEditor)
        return@registerAction
    }
    notesInlay = inlay
    // Also happens when the outer editor is closed.
    inlay.whenDisposed {
        notesInlay = null
        EditorFactory.getInstance().releaseEditor(nestedEditor)
    }
    nestedEditor.contentComponent.requestFocusInWindow()
}

pluginDisposable.whenDisposed { runOnEdt { notesInlay?.let { Disposer.dispose(it) } } }
```


## Good to know

- **Add, change and remove inlays on the UI thread**, e.g. in an action or `runOnEdt`.
- **An inlay is only in one editor.** If the file is open in two splits, the other one doesn't show it.
  Inlays are also gone after the file is closed and opened again.
- **Remove inlays when the plugin is unloaded**, otherwise they stay in open editors and run the old code.
- **Release nested editors** with `EditorFactory.getInstance().releaseEditor()`, otherwise they stay in memory.
  `addEmbeddedEditorInlay` does it for you.
- **The size of a drawing is cached.** After changing it, call `inlay.update()`. If only colours change, `inlay.repaint()` is enough.
- `paint` is called often, so load images before adding the inlay, not in `paint`.
- **Clicks on a drawing:** implement `InputHandler`, as in the first example. UI components get clicks as usual.
- **Width of components:** with `ComponentInlayAlignment.FIT_VIEWPORT_WIDTH` they are as wide as the visible part of the editor,
  but not narrower than `minimumSize`. The height is from `preferredSize`.
- **File of a nested editor:** in actions, `CommonDataKeys.VIRTUAL_FILE` was the file of the outer editor and
  `editor.virtualFile` was null. Use `FileDocumentManager.getInstance().getFile(editor.document)`.
- **Web pages work too.** Pass the component of a `JBCefBrowser` to `addComponentInlay`, see [web pages in the IDE](Browser.md).
  Dispose the browser together with the inlay.
- `addComponentInlay` and `addEmbeddedEditorInlay` are experimental, so they can change in later versions.


## See also

- [Highlights, icons and hints in the editor](Highlighting.md)
- [Editor gutter](Gutter.md)
- [Editor splits](Splits.md), to show two files next to each other
- [Inlay hints](https://plugins.jetbrains.com/docs/intellij/inlay-hints.html) in IntelliJ Platform SDK docs
- `InlayModel.java`, `ComponentInlay.kt` and `EmbeddedEditorInlay.kt` in the IntelliJ source code
