# Notifications in live plugins

How to show notifications with buttons, replace and remove them, keep them on the screen, and react to notifications of the IDE.
The examples are in Kotlin. They were run in IntelliJ IDEA 2026.3.

For a simple message use `show("...")`. To choose between notifications, hints, banners and dialogs, see [Messages and input](Messages.md).


## Quick version

```kotlin
// example: quick
import com.intellij.notification.Notification
import com.intellij.notification.NotificationAction
import com.intellij.notification.NotificationType
import liveplugin.openInBrowser
import liveplugin.registerAction

registerAction(id = "Show Notification") { event ->
    Notification("My Plugin", "Report is ready", "It has <b>3</b> warnings", NotificationType.INFORMATION)
        .addAction(NotificationAction.createSimpleExpiring("Open") { openInBrowser("https://example.com") })
        .addAction(NotificationAction.createSimple("Copy Link") { /* The notification stays after this one. */ })
        .notify(event.project)
}
```

The first parameter is the group. You can use any name: users can find it in `Settings | Appearance & Behavior | Notifications`
and turn it off. There is no need to register it in a live plugin.


## Where notifications are shown

Each notification can be in three places:

- **Popup** (the API calls it balloon) in the corner of the window. It closes after about 10 seconds, or when you open the tool window.
- **`Notifications` tool window**, until you clear it or restart the IDE.
- **Status bar**, only the last one.

Users can turn off popups for one group or for everything, so don't use a notification if something must be seen.
To check this, use `NotificationsConfiguration.getNotificationsConfiguration().areNotificationsEnabled()`.


## What to use

| To do                                             | Use                                                                        |
|---------------------------------------------------|----------------------------------------------------------------------------|
| show in one project                               | `notification.notify(project)`                                             |
| show in all projects                              | `notification.notify(null)`                                                |
| add a button which also closes the notification   | `addAction(NotificationAction.createSimpleExpiring("Text") { ... })`       |
| add a button which doesn't close it               | `addAction(NotificationAction.createSimple("Text") { ... })`               |
| change the icon                                   | `setIcon(AllIcons.Actions.Compile)`                                        |
| close the popup but keep it in the tool window    | `hideBalloon()`                                                            |
| close it and disable its buttons                  | `expire()`                                                                 |
| remove it from the tool window too                | `setRemoveWhenExpired(true)` before showing, then `expire()`               |
| run code when it's closed for good                | `whenExpired { ... }`                                                      |
| keep the popup until the user closes it           | a group with `STICKY_BALLOON`, see [the example](#reminder-which-stays-on-the-screen) |
| get current notifications                         | `ActionCenter.getNotifications(project)`                                   |
| open the tool window                              | `ActionCenter.activateLog(project)`                                        |
| know about all notifications                      | `Notifications.TOPIC`, see [the example](#close-notifications-you-dont-want) |
| show a message next to a tool window button       | `ToolWindowManager.getInstance(project).notifyByBalloon("Project", MessageType.INFO, "Text")` |
| show a notification of the operating system       | `SystemNotifications.getInstance().notify("My Plugin", "Title", "Text")`   |


## Examples

### Replace the previous notification

If you run the action many times, there is only one notification with the latest result.

```kotlin
// example: replace
import com.intellij.notification.Notification
import com.intellij.notification.NotificationType
import liveplugin.document
import liveplugin.registerAction
import liveplugin.whenDisposed

var lastNotification: Notification? = null

registerAction(id = "Count Words") { event ->
    val text = event.document?.text ?: return@registerAction
    val count = Regex("\\w+").findAll(text).count()

    lastNotification?.expire()
    lastNotification = Notification("Word Count", "$count words", NotificationType.INFORMATION).setRemoveWhenExpired(true)
    lastNotification?.notify(event.project)
}
pluginDisposable.whenDisposed { lastNotification?.expire() }
```

Calling `setTitle()` or `setContent()` doesn't change a notification which is already shown, so show a new one.

### Reminder which stays on the screen

```kotlin
// example: reminder
import com.intellij.notification.Notification
import com.intellij.notification.NotificationAction
import com.intellij.notification.NotificationDisplayType.STICKY_BALLOON
import com.intellij.notification.NotificationType
import com.intellij.notification.NotificationsConfiguration
import com.intellij.openapi.project.Project
import com.intellij.util.Alarm
import liveplugin.registerAction

NotificationsConfiguration.getNotificationsConfiguration().register("Reminders", STICKY_BALLOON)
val alarm = Alarm(Alarm.ThreadToUse.SWING_THREAD, pluginDisposable)

fun remindLater(project: Project) {
    alarm.addRequest({
        Notification("Reminders", "Time for a break", "", NotificationType.INFORMATION)
            .addAction(NotificationAction.createSimpleExpiring("Done") {})
            .addAction(NotificationAction.createSimpleExpiring("Remind Again") { remindLater(project) })
            .notify(project)
    }, 10 * 60_000)
}

registerAction(id = "Remind in 10 Minutes") { event ->
    remindLater(event.project ?: return@registerAction)
}
```

`register()` sets the default for the group. If the user has changed the group in the settings, it does nothing.
To show notifications of the group only as popups and not in the tool window, use `register("Reminders", STICKY_BALLOON, false)`.

### Close notifications you don't want

Settings can only turn off a whole group. This closes notifications by their text.

```kotlin
// example: mute
import com.intellij.notification.Notification
import com.intellij.notification.Notifications
import com.intellij.openapi.application.ApplicationManager
import liveplugin.newDisposable
import liveplugin.registerParent
import liveplugin.registerProjectOpenListener
import liveplugin.runLaterOnEdt

val unwanted = listOf(
    Regex("Take a survey", RegexOption.IGNORE_CASE),
    Regex("update.* available", RegexOption.IGNORE_CASE),
)

val listener = object : Notifications {
    override fun notify(notification: Notification) {
        val text = notification.title + " " + notification.content
        if (unwanted.any { it.containsMatchIn(text) }) {
            notification.setRemoveWhenExpired(true)
            runLaterOnEdt { notification.expire() }
        }
    }
}

ApplicationManager.getApplication().messageBus.connect(pluginDisposable).subscribe(Notifications.TOPIC, listener)
registerProjectOpenListener(pluginDisposable) { project ->
    val disposable = newDisposable().registerParent(pluginDisposable, project)
    project.messageBus.connect(disposable).subscribe(Notifications.TOPIC, listener)
}
```

You need both subscriptions, because notifications for a project aren't sent to the listener of the application.
`runLaterOnEdt` is needed because the listener can be called before the IDE adds the notification to the tool window.
If it expires too early, it stays there.

Don't call `show()` in this listener without a check, because it will be called again for your own notification.

### Show all errors in a console

```kotlin
// example: errors
import com.intellij.notification.ActionCenter
import com.intellij.notification.NotificationType
import com.intellij.openapi.util.text.StringUtil
import liveplugin.registerAction
import liveplugin.show
import liveplugin.showInConsole
import java.text.SimpleDateFormat

registerAction(id = "Show Error Notifications") { event ->
    val project = event.project ?: return@registerAction
    val errors = ActionCenter.getNotifications(project).filter { it.type == NotificationType.ERROR }
    if (errors.isEmpty()) return@registerAction show("No errors")

    val time = SimpleDateFormat("HH:mm:ss")
    val text = errors.joinToString("\n\n") {
        "${time.format(it.timestamp)} [${it.groupId}] ${it.title}\n" + StringUtil.unescapeXmlEntities(StringUtil.stripHtml(it.content, "\n"))
    }
    project.showInConsole(text, "Errors")
}
```


## Good to know

- **The title and text are HTML.** Use `StringUtil.escapeXmlEntities(text)` for text which you don't control and `<br/>` for new lines.
- **`notify()` can be called from any thread.**
- **`expire()` closes the popup and disables buttons, but the text stays in the tool window.**
  `ActionCenter.getNotifications()` doesn't return expired notifications.
- **Closing a `STICKY_BALLOON` popup expires the notification**, so its buttons in the tool window stop working too.
- **Buttons keep working after the plugin is unloaded** and run the old code.
  Use `pluginDisposable.whenDisposed { notification.expire() }` if this is a problem.
- **Don't notify about everything.** If the user is waiting for the result and can see it, they don't need a notification.
- **System notifications** are only shown if they are turned on both in the IDE and in the operating system.


## See also

- [Messages and input](Messages.md)
- [Listeners and cleanup](Listeners.md)
- [Notification balloons](https://plugins.jetbrains.com/docs/intellij/notification-balloons.html) in IntelliJ Platform SDK docs
- `Notification.java` and `NotificationsManagerImpl.java` in the IntelliJ source code
