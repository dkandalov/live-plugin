# Messages and input in live plugins

How to tell the user something, and how to ask for a choice or a value.
The examples are in Kotlin. They were run in IntelliJ IDEA 2026.3.


## Quick version

```kotlin
import com.intellij.openapi.ui.Messages
import liveplugin.registerAction
import liveplugin.show

registerAction(id = "Say Hello") { event ->
    val name = Messages.showInputDialog(event.project, "Your name:", "Say Hello", null) ?: return@registerAction
    show("Hello $name")
}
```


## What to use

Use the least disruptive one which does the job.

| You want to | Use |
|---|---|
| say what happened | [notification](#notifications) with `show("...")` |
| say something about the code at the caret, e.g. "Nothing found" | [hint](#hints) |
| show long text or output | `project.showInConsole(text, title)` |
| say something about an open file, for as long as it's true | [banner](#banner) above the editor |
| show progress | `runBackgroundTask`, see [threads and slow work](Threads.md) |
| choose one item or action | [popup](#popups) |
| ask for one value, or confirm something | [simple dialog](#simple-dialogs) |
| ask for several values | [form](#form) in a dialog |
| show something all the time | [tool window](ToolWindows.md) or a widget in the [status bar](StatusBar.md) |

If the result is already visible, e.g. in the editor, don't show a message.


## Notifications

This is the short version. See [Notifications](Notifications.md) for replacing, closing and listening to them.

```kotlin
show("Report is ready", notificationAction = NotificationAction.createSimpleExpiring("Open") { openReport() })
```

- It's shown for 10 seconds and stays in the `Notifications` tool window. `show()` works from any thread.
- **Users can turn off notification popups**, and then only see the message in the status bar and the tool window.
  Don't rely on them for something which must be seen.
- **The text is HTML.** `List<String>` is shown as `List`, and line breaks are lost.
  Do this for text which you don't control, e.g. code, errors or output of commands:
  ```kotlin
  show(StringUtil.escapeXmlEntities(text).replace("\n", "<br/>"))
  ```
- Use `notificationType = NotificationType.ERROR` when something failed, `WARNING` when the user should do something,
  and the default for the rest.
- `show()` adds the message to all open projects. To use only one, e.g. when the action makes sense only there:
  ```kotlin
  Notification("Live Plugin", "Title", "Text", NotificationType.INFORMATION).notify(project)
  ```
- Notifications stay after the plugin is unloaded, and their actions run the old code.
  If this is a problem, create `Notification` yourself and add `pluginDisposable.whenDisposed { notification.expire() }`.


## Hints

```kotlin
HintManager.getInstance().showInformationHint(editor, "Nothing found")
```

It's shown at the caret and disappears when you type. There is also `showErrorHint`. The text is HTML here too.


## Popups

A popup is quicker than a dialog: you can choose with arrows and `Enter`, and it closes when you click somewhere else.

- For values use `createPopupChooserBuilder`, as in [the example](#choose-from-a-list).
- For actions use `PopupActionGroup("Title", AnAction("...") { ... }).createPopup(event.dataContext)`,
  as in the [popup menu](../../../plugin-examples/kotlin/popup-menu/plugin.kts) example.
- Where to show it: `showInBestPositionFor(editor)` at the caret, `showInBestPositionFor(event.dataContext)` for other places,
  `showCenteredInCurrentWindow(project)` if it isn't related to anything on the screen.
- Showing a popup doesn't wait for the user. Put the code which needs the result into the callback.


## Simple dialogs

Dialogs block the whole IDE window, so only use them if you can't continue without an answer.
Unlike popups, they wait for the user and return the result:

```kotlin
val name: String? = Messages.showInputDialog(project, "Branch name:", "New Branch", null)

val isConfirmed = MessageDialogBuilder.yesNo("Delete Reports", "Delete $count reports?")
    .yesText("Delete").noText("Keep")
    .ask(project)
```

- **`null` means cancelled, and an empty string means `OK` without text.** Check for both.
- **Open them on the UI thread.** It's already so in actions. In background tasks they fail with
  `Access is allowed from Event Dispatch Thread (EDT) only`, so use `runOnEdt { Messages.showInputDialog(...) }`.
- **Don't open them in `executeCommand`, `runWriteAction` or `runOnEdtWithWriteLock`.**
  It's an IDE error (`AWT events are not allowed inside write action`). Ask first, and then make the change.
- **Don't open them when the plugin is loaded**, because this can be on IDE start. Wait until the user runs an action,
  or at least check that `isIdeStartup` is false.
- Name buttons after what they do, e.g. "Delete", not "Yes". If it can be undone, don't ask at all.


## Writing messages

- Say what happened, and if it failed, why and what to do: "Can't count commits: Git isn't installed".
- Use sentence case for text, and title case for dialog titles and buttons.
- Add a title to a notification only if it says something the text doesn't.


## Examples

### Choose from a list

Inserts today's date at the caret in one of the formats.

```kotlin
import com.intellij.openapi.editor.EditorModificationUtil
import com.intellij.openapi.ui.popup.JBPopupFactory
import liveplugin.editor
import liveplugin.executeCommand
import liveplugin.registerAction
import java.time.LocalDate
import java.time.format.DateTimeFormatter

registerAction(id = "Insert Date") { event ->
    val project = event.project ?: return@registerAction
    val editor = event.editor ?: return@registerAction
    val dates = listOf("yyyy-MM-dd", "d MMMM yyyy", "dd/MM/yyyy")
        .map { LocalDate.now().format(DateTimeFormatter.ofPattern(it)) }

    JBPopupFactory.getInstance().createPopupChooserBuilder(dates)
        .setTitle("Insert Date")
        .setItemChosenCallback { date ->
            editor.document.executeCommand(project, "Insert Date") {
                EditorModificationUtil.insertStringAtCaret(editor, date)
            }
        }
        .createPopup()
        .showInBestPositionFor(editor)
}
```

### Form

Inserts a line of repeated characters. The fields are bound to variables, which are only changed after `OK`,
so the next time the form has the last used values.

```kotlin
import com.intellij.openapi.editor.EditorModificationUtil
import com.intellij.openapi.ui.DialogBuilder
import com.intellij.ui.dsl.builder.bindIntText
import com.intellij.ui.dsl.builder.bindSelected
import com.intellij.ui.dsl.builder.bindText
import com.intellij.ui.dsl.builder.panel
import liveplugin.editor
import liveplugin.executeCommand
import liveplugin.registerAction

var pattern = "-"
var length = 80
var newLine = true

registerAction(id = "Insert Separator") { event ->
    val project = event.project ?: return@registerAction
    val editor = event.editor ?: return@registerAction

    val form = panel {
        row("Text:") {
            textField().bindText(::pattern).focused()
                .validationOnApply { if (it.text.isEmpty()) error("Enter text to repeat") else null }
        }
        row("Length:") { intTextField(1..200).bindIntText(::length) }
        row { checkBox("Add new line").bindSelected(::newLine) }
    }
    if (DialogBuilder(project).title("Insert Separator").centerPanel(form).showAndGet()) {
        editor.document.executeCommand(project, "Insert Separator") {
            EditorModificationUtil.insertStringAtCaret(editor, pattern.repeat(length).take(length) + if (newLine) "\n" else "")
        }
    }
}
```

- `validationOnApply` is checked after clicking `OK`. If it fails, the dialog stays open, the field is marked,
  and `OK` is disabled until it's fixed.
  `intTextField` checks the range itself.
- There is no example for all kinds of fields here, see
  [Kotlin UI DSL](https://plugins.jetbrains.com/docs/intellij/kotlin-ui-dsl-version-2.html).
- Inside `executeCommand { }` names such as `text` mean the document's ones, so don't use them for your variables.

### Banner

Shows a warning above the editor for `.lock` files in all projects, until it's closed.

```kotlin
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.EditorNotificationPanel
import com.intellij.ui.EditorNotificationProvider
import com.intellij.ui.EditorNotifications
import liveplugin.newDisposable
import liveplugin.registerParent
import liveplugin.registerProjectOpenListener
import liveplugin.whenDisposed
import java.util.function.Function
import javax.swing.JComponent

class LockFileBanner : EditorNotificationProvider, DumbAware {
    private val hidden = mutableSetOf<VirtualFile>()

    // Runs in background, so decide here whether to show the banner.
    override fun collectNotificationData(project: Project, file: VirtualFile): Function<in FileEditor, out JComponent?>? {
        if (!file.name.endsWith(".lock") || synchronized(hidden) { file in hidden }) return null
        // Runs on the UI thread, so only create UI here.
        return Function { fileEditor ->
            EditorNotificationPanel(fileEditor, EditorNotificationPanel.Status.Warning).apply {
                text = "This file is generated, changes will be lost"
                setCloseAction {
                    synchronized(hidden) { hidden.add(file) }
                    EditorNotifications.getInstance(project).updateNotifications(file)
                }
            }
        }
    }
}

registerProjectOpenListener(pluginDisposable) { project ->
    val notifications = EditorNotifications.getInstance(project)
    val disposable = newDisposable().registerParent(pluginDisposable, project)
    val banner = LockFileBanner()
    // Added before the extension, so that it runs after the extension is removed.
    disposable.whenDisposed { if (!project.isDisposed) notifications.removeNotificationsForProvider(banner) }
    EditorNotificationProvider.EP_NAME.getPoint(project).registerExtension(banner, disposable)
    notifications.updateAllNotifications()
}
```

- After something changes whether the banner should be shown, call `updateNotifications(file)` or `updateAllNotifications()`.
- `updateAllNotifications()` is not enough to clean up, because it ignores providers which are already removed.
  Without `removeNotificationsForProvider` the banner stays after the plugin is unloaded.
- For a link in the banner use `createActionLabel("Text") { ... }`.


## See also

- [Notification balloons](https://plugins.jetbrains.com/docs/intellij/notification-balloons.html),
  [popups](https://plugins.jetbrains.com/docs/intellij/popups.html),
  [dialogs](https://plugins.jetbrains.com/docs/intellij/dialog-wrapper.html) in IntelliJ Platform SDK docs
- [Which notification to use](https://plugins.jetbrains.com/docs/intellij/notification-types.html) in IntelliJ UI guidelines
- [Actions](Actions.md), [listeners and cleanup](Listeners.md), [threads and slow work](Threads.md),
  [tool windows](ToolWindows.md) in live plugins
