# Editor splits in live plugins

How to open files next to each other, split the editor area, move tabs between splits and resize them.
The examples are in Kotlin. They were run in IntelliJ IDEA 2026.3.


## Quick version

Opens the readme of the project to the right of the current editor.
If there is already a split on the right, the file is opened there.

```kotlin
// example: quick
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorOpenMode
import com.intellij.openapi.fileEditor.FileEditorOpenRequest
import com.intellij.openapi.project.guessProjectDir
import liveplugin.registerAction
import liveplugin.show

registerAction(id = "Open Readme to the Right") { event ->
    val project = event.project ?: return@registerAction
    val file = project.guessProjectDir()?.findChild("README.md") ?: return@registerAction show("No README.md")
    val request = FileEditorOpenRequest.withFocus(true).withOpenMode(FileEditorOpenMode.RIGHT_SPLIT)
    FileEditorManager.getInstance(project).requestOpenFile(file, request)
}
```


## What to use

| To do this                                   | Use                                                                     |
|----------------------------------------------|-------------------------------------------------------------------------|
| open a file on the right                     | `requestOpenFile` with `FileEditorOpenMode.RIGHT_SPLIT`                 |
| open a file in a separate IDE window         | `requestOpenFile` with `FileEditorOpenMode.NEW_WINDOW`                  |
| get all splits, or the current one           | `FileEditorManagerEx.getInstanceEx(project)`, `windows`, `currentWindow` |
| get the split where an action was invoked    | `event.getData(EditorWindow.DATA_KEY)`                                  |
| split in any direction                       | `window.split(...)`                                                     |
| get the next or previous split               | `manager.getNextWindow(window)`, `manager.getPrevWindow(window)`        |
| get files of a split                         | `window.fileList`, `window.selectedFile`                                |
| change side by side to one above the other   | `window.changeOrientation()`                                            |
| close a file in one split only               | `window.closeFile(file)`                                                |
| join all splits, keeping the tabs            | `manager.unsplitAllWindow()`                                            |

In this API "window" (`EditorWindow`) means one group of tabs, not a window of the operating system.
Each half of a split is an `EditorWindow`.

Only opening files is public API (and it's marked as experimental). `EditorWindow` and `FileEditorManagerEx` are internals
of the IDE which change more often, so check scripts that use them after updating the IDE.

If you only need a shortcut, the IDE already has actions for many of these.
Search for "split" in `Settings | Keymap`, or run an action by id, e.g. `SplitVertically`, `SplitHorizontally`,
`MoveTabRight`, `MoveTabDown`, `Unsplit`, `UnsplitAll`, `NextSplitter`, `MaximizeEditorInSplit`.


## Examples

### Open the test next to the class

Finds a file with the same name and `Test`, `Tests` or `Spec` at the end, and opens it on the right.
The focus stays in the current editor.

```kotlin
// example: test
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorOpenMode
import com.intellij.openapi.fileEditor.FileEditorOpenRequest
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.search.FilenameIndex
import com.intellij.psi.search.GlobalSearchScope
import liveplugin.currentFile
import liveplugin.registerAction
import liveplugin.runBackgroundTask
import liveplugin.show

registerAction(id = "Open Test to the Right") { event ->
    val project = event.project ?: return@registerAction
    val file = project.currentFile ?: return@registerAction
    val testNames = listOf("Test", "Tests", "Spec").map { "${file.nameWithoutExtension}$it.${file.extension}" }

    runBackgroundTask("Finding test") {
        val test = ReadAction.nonBlocking<VirtualFile?> {
            testNames.flatMap { FilenameIndex.getVirtualFilesByName(it, GlobalSearchScope.projectScope(project)) }.firstOrNull()
        }.inSmartMode(project).executeSynchronously()

        if (test == null) show("No test for ${file.name}")
        else {
            val request = FileEditorOpenRequest.withFocus(false).withOpenMode(FileEditorOpenMode.RIGHT_SPLIT)
            ApplicationManager.getApplication().invokeLater {
                FileEditorManager.getInstance(project).requestOpenFile(test, request)
            }
        }
    }
}
```

### Open recent files in columns

Opens the two files used before the current one, so that there are three columns of the same width.

```kotlin
// example: columns
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx
import com.intellij.openapi.fileEditor.impl.EditorHistoryManager
import com.intellij.openapi.ui.Splitter
import liveplugin.registerAction
import javax.swing.SwingConstants

registerAction(id = "Recent Files in Columns") { event ->
    val project = event.project ?: return@registerAction
    var window = FileEditorManagerEx.getInstanceEx(project).currentWindow ?: return@registerAction

    val recentFiles = EditorHistoryManager.getInstance(project).fileList // The most recent file is the last.
        .filter { it.isValid && it != window.selectedFile }
        .takeLast(2).reversed()

    recentFiles.forEachIndexed { index, file ->
        val newWindow = window.split(SwingConstants.VERTICAL, /* forceSplit = */ true, file, /* focusNew = */ false)
            ?: return@registerAction
        // The first column takes 1/3 of the width, and the second one takes 1/2 of what is left.
        (newWindow.component.parent as? Splitter)?.proportion = 1f / (recentFiles.size + 1 - index)
        window = newWindow
    }
}
```

- `SwingConstants.VERTICAL` is a vertical line between editors (side by side), `HORIZONTAL` puts the new one below.
  `Splitter.isVertical` is the opposite: it's `true` if one editor is above the other.
- With `forceSplit = false`, a window which is already in a split isn't split again:
  the file is opened in the window next to it.
- If the file is `null`, the new window shows the same file. A split always has at least one tab.

### Move the current tab to the next split

```kotlin
// example: move
import com.intellij.openapi.fileEditor.FileEditorOpenMode
import com.intellij.openapi.fileEditor.FileEditorOpenRequest
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx
import com.intellij.openapi.fileEditor.impl.EditorWindow
import liveplugin.registerAction

registerAction(id = "Move Tab to Next Split") { event ->
    val project = event.project ?: return@registerAction
    val manager = FileEditorManagerEx.getInstanceEx(project)
    val window = event.getData(EditorWindow.DATA_KEY) ?: manager.currentWindow ?: return@registerAction
    val file = window.selectedFile ?: return@registerAction
    val nextWindow = manager.getNextWindow(window)
    if (nextWindow == null || nextWindow == window) return@registerAction

    // Files are opened in the current window.
    manager.currentWindow = nextWindow
    manager.requestOpenFile(file, FileEditorOpenRequest.withFocus(true).withOpenMode(FileEditorOpenMode.DEFAULT))
        .thenRun { window.closeFile(file) }
}
```

- The file is opened in the new place first and closed after that, so it's never closed completely.
- When the last tab of a split is closed, the split disappears.

### Make the current split wider

Makes the current editor take 70% of the split. Use it again to make both sides equal.

```kotlin
// example: resize
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx
import com.intellij.openapi.ui.Splitter
import liveplugin.registerAction
import javax.swing.SwingUtilities
import kotlin.math.abs

registerAction(id = "Toggle Wide Split") { event ->
    val project = event.project ?: return@registerAction
    val window = FileEditorManagerEx.getInstanceEx(project).currentWindow ?: return@registerAction
    val splitter = window.component.parent as? Splitter ?: return@registerAction // Not in a split.

    // Proportion is the size of the first component, i.e. the left or the top one.
    val isFirst = SwingUtilities.isDescendingFrom(window.component, splitter.firstComponent)
    val wide = if (isFirst) 0.7f else 0.3f
    splitter.proportion = if (abs(splitter.proportion - wide) < 0.01f) 0.5f else wide
}
```

With more than two editors, splits are nested: a component of a `Splitter` can be another `Splitter`.
Go up through `parent` to resize the outer ones.

### Switch the layout of an editor with preview

Some editors are split inside one tab, e.g. Markdown has text and preview. This is a different API, `TextEditorWithPreview`.

```kotlin
// example: preview
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.TextEditorWithPreview
import com.intellij.openapi.fileEditor.TextEditorWithPreview.Layout.SHOW_EDITOR
import com.intellij.openapi.fileEditor.TextEditorWithPreview.Layout.SHOW_EDITOR_AND_PREVIEW
import liveplugin.registerAction
import liveplugin.show

registerAction(id = "Toggle Preview") { event ->
    val project = event.project ?: return@registerAction
    val editor = FileEditorManager.getInstance(project).selectedEditor as? TextEditorWithPreview
        ?: return@registerAction show("This editor has no preview")
    editor.setLayout(if (editor.getLayout() == SHOW_EDITOR) SHOW_EDITOR_AND_PREVIEW else SHOW_EDITOR)
}
```


## Good to know

- **Use the UI thread** for everything here except `requestOpenFile`, which can be called from any thread.
  Actions already run on it. See [Threads](Threads.md).
- **`requestOpenFile` doesn't wait.** It returns `CompletableFuture`, so use `thenRun` for what comes next.
  Don't call `get()` or `join()` on the UI thread, because the file can't open while you wait.
- **`withFocus(false)` still shows the file and makes its split the current one.**
  To leave the current split as it is, add `.withSelectAsCurrent(false)`.
  But then, if the split already has tabs, the file is added as a tab in the background and you don't see it.
- **`RIGHT_SPLIT` can show the file on the left.** If the current editor is already the right half of a split
  and the file is open in the left half, the IDE selects that tab instead of making a new split.
  Use `window.split(SwingConstants.VERTICAL, true, file, false)` if you always want a new one.
- **Each split has its own `Editor`** for the same file. They share the `Document` but have separate carets, selections and highlights.
- **Don't keep `EditorWindow` in a variable for long.** It's not valid after the split is closed. Ask for `windows` again.
- **`windows` also has tabs which were moved out to separate windows of the IDE.**
  Use `manager.splitters.windows` for the active one only.
- **`getSiblings()` and `unsplit()` can't be used from Kotlin** because they are internal. Use `getNextWindow()` or the `Unsplit` action.


## See also

- [Highlights, icons and hints in the editor](Highlighting.md)
- [Finding files and code](Finding.md)
- [Tool windows](ToolWindows.md)
- `EditorWindow.kt`, `FileEditorManagerEx.kt` and `FileEditorOpenRequest.kt` in `platform/platform-impl` in the IntelliJ source code
