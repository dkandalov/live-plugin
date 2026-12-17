# Actions in live plugins

How to name an action, choose a shortcut and a menu for it, and decide when it's available.
The examples are in Kotlin. They were run in IntelliJ IDEA 2026.3 on macOS.


## Quick version

```kotlin
import liveplugin.registerAction
import liveplugin.show

registerAction(id = "Show Project Path", keyStroke = "ctrl alt shift P") { event ->
    show(event.project?.basePath)
}
```

The action is in `Help | Find Action`, and is removed when the plugin is unloaded or run again.
Shortcut and menu are optional. An action you rarely use is fine with just `Find Action`.


## Name

The `id` is also the text in menus, so write it as text for people.

- Start with a verb and use title case: `Copy File Path`, not `copyFilePath` or `File Path Plugin`.
- Add `...` if the action asks for something before doing its job: `Rename Branch...`.
- The id must be unique in the IDE. A taken id fails with `Action with id '...' is already registered`.
- Choose the id once. Shortcuts assigned in Settings are stored by id, so a renamed action doesn't have them.
- Text of your own `AnAction` class is replaced with the id too.
- Avoid `_` in the text. It marks the next letter as a menu mnemonic and isn't displayed: `my_file` becomes `myfile`.


## Shortcut

| Write | Result |
|---|---|
| `ctrl alt shift P` | one keystroke |
| `alt C, alt D` | two keystrokes, one after another |
| `cmd shift P` | `⇧⌘P` on macOS. `meta` is the same as `cmd` |
| `ctrl shift p` | fails with `Invalid keystroke`, because letters must be uppercase |

- `ctrl` is the Control key on all systems. It doesn't become `⌘` on macOS.
- There is no warning if the shortcut is taken. Both actions keep it, but only one of them runs: the first one which is enabled.
  Look it up in `Settings | Keymap` with "Find Actions by Shortcut" before choosing.
- A shortcut assigned in Settings wins: on the next run `keyStroke` from the code is not added.
  If you only remove the shortcut in Settings, it comes back on the next run. Remove `keyStroke` from the code instead.


## Where to show it

Pass one of `ActionGroupIds` (or any other group id) as `actionGroupId`:

| The action is about | Group |
|---|---|
| code or text at the caret | `ActionGroupIds.EditorPopupMenu` |
| selected files | `"ProjectViewPopupMenu"` |
| a tab of the editor | `"EditorTabPopupMenu"` |
| creating a file | `ActionGroupIds.NewFileMenu` |
| generating code | `ActionGroupIds.GeneratePopupMenu` |
| anything else | `ActionGroupIds.Menu.Tools` |

- The action is added at the end. Use `positionInGroup = Constraints.FIRST` or
  `Constraints(Anchor.AFTER, "<action id>")` to move it.
- Add only actions you use often. Context menus are already long.
- `ActionGroupIds.Toolbar` is for the old UI. An action added to `Toolbar.Main` didn't appear in the new UI.
- If you have several related actions, show them in one popup. See the
  [popup-menu example](../../../plugin-examples/kotlin/popup-menu/plugin.kts).


## When it's available

By default, an action is always enabled. Override `update()` if it only makes sense sometimes:

- **Hide it** (`isEnabledAndVisible = false`) if it isn't relevant here, e.g. a Markdown action in a Java file.
  This is a good default for context menus.
- **Disable it** (`isEnabled = false`) if it's relevant but can't run now, e.g. nothing is selected.
  It's grey in the editor menu, but some menus, including `Tools`, don't show disabled actions.

`update()` is called often, so it must be fast: no file system, network or searching.
If the answer is slow to find, leave the action enabled, and explain the problem when it runs.

Override `getActionUpdateThread()` as well and return `BGT`, unless `update()` uses Swing components.
Then it runs in background, where it's safe to read files and code structure (PSI). The default is `EDT`, the UI thread.


## When it runs

- The code runs on the UI thread, so anything slow freezes the IDE. Use `runBackgroundTask`, as in [the example](#slow-work).
  See also [threads and slow work](Threads.md).
- `event.project` is null if no project is open, and the editor and file are null if there are none in the current context.
- Take what you need from `event` at the start. It can't be used later, e.g. in a background task or in another action.
- Change documents in a command, so that changes can be undone. `registerEditorAction` does this and supports multiple carets.
- Say what happened if it isn't visible in the editor: `show("...")`.
- Don't keep projects, editors or files in fields of the action, because it lives longer than they do.
- An exception doesn't break the IDE or the action. It's reported as an IDE error, with the line number in `plugin.kts`.


## Examples

### Available only in some files

Counts words in Markdown files, in the selected text or in the whole file.

```kotlin
// example: context
import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.project.DumbAware
import liveplugin.ActionGroupIds
import liveplugin.registerAction
import liveplugin.show

class CountWordsAction : AnAction(), DumbAware {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(event: AnActionEvent) {
        val file = event.getData(CommonDataKeys.VIRTUAL_FILE)
        val editor = event.getData(CommonDataKeys.EDITOR)
        event.presentation.isEnabledAndVisible = editor != null && file?.extension == "md"
    }

    override fun actionPerformed(event: AnActionEvent) {
        val editor = event.getData(CommonDataKeys.EDITOR) ?: return
        val text = editor.selectionModel.selectedText ?: editor.document.text
        show("Words: " + text.split(Regex("\\s+")).count { it.isNotEmpty() })
    }
}

registerAction(id = "Count Words", actionGroupId = ActionGroupIds.EditorPopupMenu, action = CountWordsAction())
    .templatePresentation.icon = AllIcons.Actions.Words
```

`DumbAware` means the action also works while the IDE is indexing. Remove it if the action uses indexes, e.g. finds classes.
Actions registered with a lambda are always available during indexing.

### Slow work

```kotlin
// example: slow
import liveplugin.registerAction
import liveplugin.runBackgroundTask
import liveplugin.runShellCommand
import liveplugin.show

registerAction(id = "Count Commits") { event ->
    val projectPath = event.project?.basePath ?: return@registerAction
    runBackgroundTask("Counting commits") {
        val result = runShellCommand("git", "-C", projectPath, "rev-list", "--count", "HEAD")
        show(if (result.exitCode == 0) "Commits: ${result.stdout}" else "Failed to count commits: ${result.stderr}")
    }
}
```

### Change text

Wraps the selected text in backticks, for each caret. It can be undone as a single change.

```kotlin
// example: edit
import liveplugin.registerEditorAction

registerEditorAction(id = "Wrap in Backticks") { editor, caret, _ ->
    val text = caret.selectedText ?: return@registerEditorAction
    editor.document.replaceString(caret.selectionStart, caret.selectionEnd, "`$text`")
}
```


## See also

- [ide-actions](../../../plugin-examples/kotlin/ide-actions/plugin.kts) and
  [text-editor](../../../plugin-examples/kotlin/text-editor/plugin.kts) examples
- [Action system](https://plugins.jetbrains.com/docs/intellij/action-system.html) in IntelliJ Platform SDK docs
- [Tool windows in live plugins](ToolWindows.md)
