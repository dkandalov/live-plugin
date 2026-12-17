# Tool windows in live plugins

How to name a tool window, give it an icon, and decide what happens when its content is closed.
The examples are in Kotlin. They were run in IntelliJ IDEA 2026.3 with the new UI.


## Quick version

For a personal script, this is enough:

```kotlin
import com.intellij.icons.AllIcons
import liveplugin.registerProjectToolWindow
import javax.swing.JLabel

if (project != null) {
    registerProjectToolWindow("Notes", JLabel("Hello"), icon = AllIcons.Toolwindows.ToolWindowTodo)
}
```

The tool window appears on the right and is removed when the plugin is unloaded or run again.
Use `registerIdeToolWindow("Notes") { project -> ... }` to add it to all open projects, including those opened later.

Optional parameters:
- **`icon`** is worth setting, because without it you get the same generic icon as every other tool window without an icon;
- **`canCloseContent`** is `false` by default. If it's `true`, there is an "×" next to the title, and one click on it leaves the window empty.

These functions create the content immediately (`registerIdeToolWindow` does it for each project).
If it's slow to create, or you need several tabs, use `RegisterToolWindowTask` as in [the examples](#examples).


## Name

- Use one or two words in title case which say what is inside: `File History`, not `My Plugin Tool Window`.
- The name is also the id, and it must be unique in the project. Registering a taken id, e.g. `Project`, fails with
  `window with id="Project" is already registered`.
- Avoid ids used by the IDE: `Project`, `Run`, `Debug`, `Find`, `Commit`, `Services`, `Problems View`, etc.
  (see [ToolWindowId](https://github.com/JetBrains/intellij-community/blob/master/platform/ide-core/src/com/intellij/openapi/wm/ToolWindowId.java)).
- Choose the id once. The IDE remembers position and visibility by id, so a renamed tool window starts from defaults.
- To show a different title, keep the id and set `toolWindow.stripeTitle = "Notes"`.
- Each tool window gets an action to open it: `Activate<id without spaces>ToolWindow`, e.g. `ActivateFileHistoryToolWindow`.


## Icon

The easiest option is one of the IDE icons, which already have dark and large versions:

```kotlin
icon = AllIcons.Toolwindows.ToolWindowBookmarks
```

Prefer an icon that no visible tool window has, because in the new UI the buttons may have no text.

For your own icon, put SVG files into the plugin folder:

| File | Size | Used for |
|---|---|---|
| `notes.svg` | 16×16 | light theme, compact mode |
| `notes_dark.svg` | 16×16 | dark theme, compact mode |
| `notes@20x20.svg` | 20×20 | light theme |
| `notes@20x20_dark.svg` | 20×20 | dark theme |

```kotlin
val icon = IconLoader.findIcon("notes.svg", URLClassLoader(arrayOf(File(pluginPath).toURI().toURL()), null))
```

- Load it with a class loader, as above. `IconLoader.findIcon(url)` also works and finds the dark version,
  but ignores the 20×20 files and stretches the small icon.
- Use simple grey shapes: `#6C707E` for light and `#CED0D6` for dark theme.
- To show that there is something new, add a badge to the icon instead of replacing it.


## When all content is closed

A tool window contains one or more "contents", which are shown as tabs. This is what happens when the last one is closed:

| Setup | Tool window | Its button | When opened again |
|---|---|---|---|
| `canCloseContent = true` | hides | stays | "Nothing to show" |
| `emptyText` was changed | stays open and shows the text | stays | shows the text |
| `setToHideOnEmptyContent(true)` | hides | **disappears** | "Nothing to show" |
| `canCloseContent = false` | can't be closed by user | stays | shows the content |

**Closed content doesn't come back by itself**, even with `contentFactory`, which is only called once.
`RegisterToolWindowTask` has `canCloseContent = true` by default, unlike the functions from the quick version.

Choose one of these:

- **One permanent view** (tree, chart, settings): use `canCloseContent = false`. This is right for most live plugins.
- **Tabs opened by user** (notes, queries): let users close them, and set `emptyText` with a link to add a new one.
- **Results of an action** (search, report): use `setToHideOnEmptyContent(true)`.
  Next time add the new content first and then call `toolWindow.show()`, which also brings the button back.

`registerToolWindow(id) { ... }`, the version with a builder, has `hideOnEmptyContent = true` by default,
so its button disappears unless you change that.


## Examples

### Single view

Has an icon, can't be closed, and creates its content when opened for the first time.

```kotlin
// example: single-view
import com.intellij.icons.AllIcons
import com.intellij.openapi.Disposable
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.SimpleToolWindowPanel
import com.intellij.openapi.wm.RegisterToolWindowTask
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowAnchor
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBScrollPane
import liveplugin.newDisposable
import liveplugin.registerParent
import liveplugin.registerProjectOpenListener
import liveplugin.runOnEdt

class OpenFilesView(project: Project) : SimpleToolWindowPanel(true), Disposable {
    val list = JBList("one.kt", "two.kt")

    init {
        list.emptyText.text = "No files opened"
        setContent(JBScrollPane(list))
        // Subscribe to events with "this" as the parent, e.g. project.messageBus.connect(this)
    }

    override fun dispose() {}
}

class OpenFilesFactory : ToolWindowFactory, DumbAware {
    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val view = OpenFilesView(project)
        val content = toolWindow.contentManager.factory.createContent(view, null, false)
        content.setDisposer(view)
        content.preferredFocusableComponent = view.list
        toolWindow.contentManager.addContent(content)
    }
}

registerProjectOpenListener(pluginDisposable) { project ->
    runOnEdt {
        val toolWindow = ToolWindowManager.getInstance(project).registerToolWindow(
            RegisterToolWindowTask(
                id = "Open Files",
                anchor = ToolWindowAnchor.RIGHT,
                icon = AllIcons.Toolwindows.ToolWindowBookmarks,
                canCloseContent = false,
                contentFactory = OpenFilesFactory()
            )
        )
        newDisposable { toolWindow.remove() }.registerParent(pluginDisposable, project)
    }
}
```

### Tabs

Users can close all the tabs and then add a new one from the empty tool window.

```kotlin
// example: tabs
import com.intellij.icons.AllIcons
import com.intellij.openapi.wm.RegisterToolWindowTask
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowAnchor
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.openapi.wm.ex.ToolWindowEx
import com.intellij.ui.SimpleTextAttributes.LINK_PLAIN_ATTRIBUTES
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import liveplugin.newDisposable
import liveplugin.registerParent
import liveplugin.runOnEdt

var noteNumber = 0

fun ToolWindow.addNote() {
    val textArea = JBTextArea()
    val content = contentManager.factory.createContent(JBScrollPane(textArea), "Note ${++noteNumber}", false)
    content.preferredFocusableComponent = textArea
    contentManager.addContent(content)
    contentManager.setSelectedContent(content, true)
}

project?.let { project ->
    runOnEdt {
        val toolWindow = ToolWindowManager.getInstance(project).registerToolWindow(
            RegisterToolWindowTask(
                id = "Notes",
                anchor = ToolWindowAnchor.RIGHT,
                icon = AllIcons.Toolwindows.ToolWindowTodo,
                canCloseContent = true
            )
        )
        newDisposable { toolWindow.remove() }.registerParent(pluginDisposable, project)

        (toolWindow as ToolWindowEx).emptyText?.apply {
            text = "No notes added"
            appendLine("Add note", LINK_PLAIN_ATTRIBUTES) { toolWindow.addNote() }
        }
        toolWindow.addNote()
    }
}
```


## Layout

- **Side:** `LEFT` or `RIGHT` for trees and lists, `BOTTOM` for tables, logs and anything wide.
- **Toolbar:** on top in side tool windows (`SimpleToolWindowPanel(true)`), on the left in bottom ones (`SimpleToolWindowPanel(false)`).
  Call `toolbar.targetComponent = panel`, otherwise its actions depend on what is focused.
- **Empty state:** say what is missing ("No notes added") and offer one or two actions.
- **Keyboard:** set `preferredFocusableComponent`, so that users can start typing or navigating right away.


## Reloading the plugin

- Always remove the tool window with the plugin, as in the examples. Otherwise, the next run fails because the id is taken.
- Position is remembered between runs. If you change `anchor` in the code and nothing happens, the remembered position is used.
  Move the tool window in the IDE, or call `toolWindow.setAnchor(ToolWindowAnchor.BOTTOM, null)`.
- A hidden button is remembered too. `toolWindow.show()` brings it back, `toolWindow.isShowStripeButton = true` is ignored in the new UI.
- `project` is null when plugins run on IDE start, so `project?.let { ... }` does nothing then.
  Use `registerProjectOpenListener`, as in the first example, for tool windows which should always be there.


## See also

- [Tool windows](https://plugins.jetbrains.com/docs/intellij/tool-windows.html) in IntelliJ Platform SDK docs
- [Tool window](https://plugins.jetbrains.com/docs/intellij/tool-window.html) and
  [empty state](https://plugins.jetbrains.com/docs/intellij/empty-state.html) UI guidelines
