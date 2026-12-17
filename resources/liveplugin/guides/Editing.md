# Changing code and files in live plugins

How to read and change text in the editor, change many files, and create new ones.
The examples are in Kotlin. They were run in IntelliJ IDEA 2026.3.


## Quick version

```kotlin
import liveplugin.document
import liveplugin.executeCommand
import liveplugin.registerAction

registerAction(id = "Add Draft Header") { event ->
    val project = event.project ?: return@registerAction
    val document = event.document ?: return@registerAction
    document.executeCommand(project, description = "Add Draft Header") {
        insertString(0, "DRAFT\n\n")
    }
}
```


## What to use

The same file has several representations. Choose by what you want to do:

| | What it is | Use it to | Get it from |
|---|---|---|---|
| `Editor` | open editor | read and move carets, selections | `event.editor`, `project.currentEditor` |
| `Document` | text of a file, including unsaved changes | change text | `event.document`, `virtualFile.document` |
| `PsiFile` | parsed code | find or change classes, functions etc. | `event.psiFile`, `project.currentPsiFile` |
| `VirtualFile` | file or folder | create, rename, move, delete | `event.virtualFile`, `project.currentFile` |

- All of them can be null, e.g. there is no open editor. `document` is also null for folders and binary files.
- To change text, **use the document even if the file isn't open**. Don't write to the file with `java.io.File`:
  you miss changes which aren't saved yet, and the IDE doesn't see your change until it refreshes the file.
- Don't keep documents and PSI in variables for a long time. Keep the `VirtualFile` and get them again.


## Changing a document

Changes must be in a command, which makes undo work, and need a write lock.
`document.executeCommand(project, "Name") { ... }` does both, and can be called from any thread.

- **One command is one undo.** Do all changes of an action in one `executeCommand`. If commands are nested, only the outer one counts.
- **Always add a description.** It's the name in the menu, e.g. "Undo Sort Lines". Without it, it's only "Undo".
- **Calculate first, then change.** If your code fails in the middle of a command, the changes made before that stay in the document.
- **Only use `\n` for line breaks.** `\r\n` fails with `Wrong line separators`, for example in output of commands on Windows.
  Fix it with `StringUtil.convertLineSeparators(text)`. The IDE saves the file with its original line breaks.
- **Change from the end to the start** if there are several changes. Each change moves the text after it,
  so offsets calculated before are wrong.
- Inside `executeCommand` the document is `this`, so `text` is the document's text, even if you have your own variable `text`.
- Read-only files fail with `ReadOnlyModificationException`. Check this before the command,
  and let the IDE ask the user: `FileDocumentManager.getInstance().requestWriting(document, project)`.
  It returns false if the file can't be changed. It also asks before changing files outside of the project.


## Carets and selections

There can be several carets. `editor.caretModel.offset` is only one of them.

- `registerEditorAction` runs your code for each caret, see [actions](Actions.md).
- In other code use `editor.caretModel.runForEachCaret { caret -> ... }` inside `executeCommand`.
- `EditorModificationUtil.insertStringAtCaret(editor, text)` replaces the selection and moves the caret after the text.
  `insertString(offset, text)` doesn't. Both work with one caret.


## Saving

The IDE saves files by itself, so usually you don't need to do anything.

- If another program is going to read the file, save it first: `FileDocumentManager.getInstance().saveDocument(document)`,
  or `saveAllDocuments()`. Do this on the UI thread.
- After another program changed the file, call `virtualFile.refresh(true, false)`, otherwise you might see the old text.
- If it created the file, find it with `LocalFileSystem.getInstance().refreshAndFindFileByPath(path)`.


## Files and folders

Creating, renaming and deleting need a write lock: `runOnEdtWithWriteLock { ... }`.

- `VfsUtil.createDirectoryIfMissing(parent, "some/path")` creates all folders in the path.
- `folder.findOrCreateChildData(null, "name.txt")` returns the existing file if there is one, so check it before writing.
- In a project with Git, the IDE might ask the user whether to add the new file to Git.
- `VfsUtil.saveText(file, text)` is fine for a file which you've just created. For other files change the document.


## Changing code with PSI

Documents are best for text, and PSI for code, because it knows what is a function and what is a comment.

- **PSI doesn't see changes in the document until you commit it:** `PsiDocumentManager.getInstance(project).commitDocument(document)`.
  This isn't related to Git or saving. Do this if you change the document and then use PSI in the same code.
- To change PSI use `WriteCommandAction.runWriteCommandAction(project) { ... }`.
- If you change PSI and then the document in the same command, IntelliJ docs recommend to call
  `PsiDocumentManager.getInstance(project).doPostponedOperationsAndUnblockDocument(document)` in between.
- To rename something everywhere use refactoring, as in the [Kotlin intention](../../../plugin-examples/kotlin/kotlin-intention/plugin.kts) example.


## Examples

### Change selected lines

Sorts selected lines, including lines which are selected only partially.

```kotlin
// example: sort
import com.intellij.openapi.util.TextRange
import liveplugin.editor
import liveplugin.executeCommand
import liveplugin.registerAction

registerAction(id = "Sort Selected Lines") { event ->
    val project = event.project ?: return@registerAction
    val editor = event.editor ?: return@registerAction
    val document = editor.document
    val selection = editor.selectionModel
    if (!selection.hasSelection()) return@registerAction

    val firstLine = document.getLineNumber(selection.selectionStart)
    // Minus one, so that it doesn't include the next line if the selection ends with a line break.
    val lastLine = document.getLineNumber(selection.selectionEnd - 1)
    val from = document.getLineStartOffset(firstLine)
    val to = document.getLineEndOffset(lastLine)
    val sorted = document.getText(TextRange(from, to)).lines().sorted().joinToString("\n")

    document.executeCommand(project, "Sort Selected Lines") {
        replaceString(from, to, sorted)
    }
}
```

### Change many files

Removes spaces at the end of lines in files selected in the `Project` tool window, as one undo step.

```kotlin
// example: many
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.command.WriteCommandAction
import liveplugin.document
import liveplugin.registerAction
import liveplugin.show

registerAction(id = "Remove Trailing Spaces") { event ->
    val project = event.project ?: return@registerAction
    val files = event.getData(CommonDataKeys.VIRTUAL_FILE_ARRAY) ?: return@registerAction
    val trailingSpaces = Regex("[ \t]+$", RegexOption.MULTILINE)

    val changes = files.filter { it.isWritable }
        .mapNotNull { it.document }
        .associateWith { document -> trailingSpaces.findAll(document.text).map { it.range }.toList() }
        .filterValues { it.isNotEmpty() }

    if (changes.isNotEmpty()) {
        WriteCommandAction.runWriteCommandAction(project, "Remove Trailing Spaces", null, {
            changes.forEach { (document, ranges) ->
                // From the end, so that the rest of the ranges are still correct.
                ranges.reversed().forEach { document.deleteString(it.first, it.last + 1) }
            }
        })
    }
    show("Changed files: ${changes.size}")
}
```

### Create a file

Creates a Markdown file for today in the `notes` folder of the project, or opens the existing one.

```kotlin
// example: note
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.guessProjectDir
import com.intellij.openapi.vfs.VfsUtil
import liveplugin.registerAction
import liveplugin.runOnEdtWithWriteLock
import java.time.LocalDate

registerAction(id = "Open Daily Note") { event ->
    val project = event.project ?: return@registerAction
    val projectDir = project.guessProjectDir() ?: return@registerAction
    val today = LocalDate.now().toString()

    val file = runOnEdtWithWriteLock {
        val notes = VfsUtil.createDirectoryIfMissing(projectDir, "notes")
        notes.findChild("$today.md")
            ?: notes.createChildData(null, "$today.md").also { VfsUtil.saveText(it, "# $today\n\n") }
    }
    OpenFileDescriptor(project, file, file.length.toInt()).navigate(true)
}
```


## See also

- [Documents](https://plugins.jetbrains.com/docs/intellij/documents.html),
  [virtual files](https://plugins.jetbrains.com/docs/intellij/virtual-file.html),
  [modifying PSI](https://plugins.jetbrains.com/docs/intellij/modifying-psi.html) in IntelliJ Platform SDK docs
- [PSI viewer](https://plugins.jetbrains.com/docs/intellij/explore-api.html) to see PSI of a file
- [Actions](Actions.md), [threads and slow work](Threads.md), [messages and input](Messages.md) in live plugins
