# Status bar in live plugins

How to add your own widgets to the status bar at the bottom of the IDE window: text, icons, lists and custom components.
The examples are in Kotlin. They were run in IntelliJ IDEA 2026.3.

The examples add widgets directly to the status bar, so they also work in older versions of LivePlugin.
There is also a shorter way, see [registerWidget](#registerwidget).


## Quick version

To show a message for a short time:

```kotlin
// example: message
import com.intellij.openapi.wm.StatusBar
import liveplugin.registerAction

registerAction(id = "Show Status Bar Message") { event ->
    StatusBar.Info.set("Hello", event.project)
}
```

To add a widget, which shows the current time:

```kotlin
// example: clock
import com.intellij.openapi.startup.StartupManager
import com.intellij.openapi.wm.StatusBarWidget
import com.intellij.openapi.wm.WindowManager
import liveplugin.newDisposable
import liveplugin.registerParent
import liveplugin.registerProjectOpenListener
import liveplugin.runLaterOnEdt
import liveplugin.whenDisposed
import java.awt.Component
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import javax.swing.Timer

class Clock : StatusBarWidget, StatusBarWidget.TextPresentation {
    override fun ID() = "Clock"
    override fun getPresentation() = this
    override fun getText() = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm"))
    override fun getTooltipText() = "Current time"
    override fun getAlignment() = Component.CENTER_ALIGNMENT
}

fun addWidget(createWidget: () -> StatusBarWidget) {
    registerProjectOpenListener(pluginDisposable) { project ->
        StartupManager.getInstance(project).runAfterOpened {
            runLaterOnEdt {
                val disposable = newDisposable().registerParent(pluginDisposable, project)
                WindowManager.getInstance().getStatusBar(project)?.addWidget(createWidget(), "before Position", disposable)
            }
        }
    }
}
addWidget { Clock() }

val timer = Timer(10_000) {
    WindowManager.getInstance().allProjectFrames.forEach { it.statusBar?.updateWidget("Clock") }
}
timer.start()
pluginDisposable.whenDisposed { timer.stop() }
```

- `addWidget` adds the widget to open projects and to projects which you open later, and removes it when the plugin is unloaded.
- `"before Position"` is the place: on the left of the cursor position. You can also use `"after <id>"` with the id of any widget.
- The widget doesn't change by itself. The IDE calls `getText()` again only after `updateWidget()`.


## What to use

| To show                                    | Use                                                           |
|--------------------------------------------|---------------------------------------------------------------|
| a message for a short time                 | `StatusBar.Info.set("Text", project)`                         |
| text, maybe with an action on click        | `StatusBarWidget.TextPresentation`                            |
| an icon, maybe with an action on click     | `StatusBarWidget.IconPresentation`                            |
| a value which can be chosen from a list    | `StatusBarWidget.MultipleTextValuesPresentation`              |
| anything else, e.g. a progress bar         | `CustomStatusBarWidget`                                       |
| progress of a background task              | `runBackgroundTask`, see [Background work and threads](Threads.md) |

The status bar is small and always visible. Use it for something which you look at often.
To tell the user that something has happened, use a [notification](Notifications.md).


## Examples

### Icon which turns something on and off

```kotlin
// example: icon
import com.intellij.icons.AllIcons
import com.intellij.ide.PowerSaveMode
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.startup.StartupManager
import com.intellij.openapi.wm.StatusBarWidget
import com.intellij.openapi.wm.WindowManager
import com.intellij.util.Consumer
import liveplugin.newDisposable
import liveplugin.registerParent
import liveplugin.registerProjectOpenListener
import liveplugin.runLaterOnEdt
import java.awt.event.MouseEvent

class PowerSaveSwitch : StatusBarWidget, StatusBarWidget.IconPresentation {
    override fun ID() = "Power Save Switch"
    override fun getPresentation() = this
    override fun getIcon() = if (PowerSaveMode.isEnabled()) AllIcons.Actions.Pause else AllIcons.Actions.Lightning
    override fun getTooltipText() = if (PowerSaveMode.isEnabled()) "Power save mode is on" else "Power save mode is off"
    override fun getClickConsumer() = Consumer<MouseEvent> { PowerSaveMode.setEnabled(!PowerSaveMode.isEnabled()) }
}

fun addWidget(createWidget: () -> StatusBarWidget) {
    registerProjectOpenListener(pluginDisposable) { project ->
        StartupManager.getInstance(project).runAfterOpened {
            runLaterOnEdt {
                val disposable = newDisposable().registerParent(pluginDisposable, project)
                WindowManager.getInstance().getStatusBar(project)?.addWidget(createWidget(), "before Position", disposable)
            }
        }
    }
}
addWidget { PowerSaveSwitch() }

// Also called when the mode is changed in the menu.
ApplicationManager.getApplication().messageBus.connect(pluginDisposable).subscribe(PowerSaveMode.TOPIC, PowerSaveMode.Listener {
    WindowManager.getInstance().allProjectFrames.forEach { it.statusBar?.updateWidget("Power Save Switch") }
})
```

### Choose a value from a list

```kotlin
// example: list
import com.intellij.icons.AllIcons
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.startup.StartupManager
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.wm.StatusBarWidget
import com.intellij.openapi.wm.WindowManager
import liveplugin.newDisposable
import liveplugin.registerParent
import liveplugin.registerProjectOpenListener
import liveplugin.runLaterOnEdt

val key = "my-plugin.environment"

class Environment : StatusBarWidget, StatusBarWidget.MultipleTextValuesPresentation {
    override fun ID() = "Environment"
    override fun getPresentation() = this
    override fun getSelectedValue() = PropertiesComponent.getInstance().getValue(key, "Local")
    override fun getIcon() = AllIcons.Nodes.Deploy
    override fun getTooltipText() = "Environment for scripts"
    override fun getPopup() =
        JBPopupFactory.getInstance().createPopupChooserBuilder(listOf("Local", "Staging", "Production"))
            .setTitle("Environment")
            .setSelectedValue(getSelectedValue(), true)
            .setItemChosenCallback { value ->
                PropertiesComponent.getInstance().setValue(key, value)
                WindowManager.getInstance().allProjectFrames.forEach { it.statusBar?.updateWidget(ID()) }
            }
            .createPopup()
}

fun addWidget(createWidget: () -> StatusBarWidget) {
    registerProjectOpenListener(pluginDisposable) { project ->
        StartupManager.getInstance(project).runAfterOpened {
            runLaterOnEdt {
                val disposable = newDisposable().registerParent(pluginDisposable, project)
                WindowManager.getInstance().getStatusBar(project)?.addWidget(createWidget(), "before Position", disposable)
            }
        }
    }
}
addWidget { Environment() }
```

Other plugins can get the value with `PropertiesComponent.getInstance().getValue("my-plugin.environment")`.

### Text about the current file

Shows the number of words in the current file:

```kotlin
// example: words
import com.intellij.openapi.application.readAction
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.startup.StartupManager
import com.intellij.openapi.wm.StatusBar
import com.intellij.openapi.wm.StatusBarWidget
import com.intellij.openapi.wm.WindowManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import liveplugin.newDisposable
import liveplugin.registerParent
import liveplugin.registerProjectOpenListener
import liveplugin.runLaterOnEdt
import java.awt.Component

class WordCount : StatusBarWidget, StatusBarWidget.TextPresentation {
    private val scope = CoroutineScope(Dispatchers.Default)
    @Volatile private var text = ""

    override fun ID() = "Word Count"
    override fun getPresentation() = this
    override fun getText() = text
    override fun getTooltipText() = "Words in the current file"
    override fun getAlignment() = Component.CENTER_ALIGNMENT

    override fun install(statusBar: StatusBar) {
        scope.launch {
            // The block is cancelled and started again when you switch to another file.
            statusBar.currentEditor.collectLatest { fileEditor ->
                val document = (fileEditor as? TextEditor)?.editor?.document
                var lastStamp = -1L
                while (document != null) {
                    if (document.modificationStamp != lastStamp) {
                        lastStamp = document.modificationStamp
                        val content = readAction { document.immutableCharSequence }
                        show(statusBar, "${Regex("\\w+").findAll(content).count()} words")
                    }
                    delay(1000)
                }
                show(statusBar, "")
            }
        }
    }

    private fun show(statusBar: StatusBar, newText: String) {
        text = newText
        statusBar.updateWidget(ID())
    }

    override fun dispose() = scope.cancel()
}

fun addWidget(createWidget: () -> StatusBarWidget) {
    registerProjectOpenListener(pluginDisposable) { project ->
        StartupManager.getInstance(project).runAfterOpened {
            runLaterOnEdt {
                val disposable = newDisposable().registerParent(pluginDisposable, project)
                WindowManager.getInstance().getStatusBar(project)?.addWidget(createWidget(), "before Position", disposable)
            }
        }
    }
}
addWidget { WordCount() }
```

Use `statusBar.project` if the text depends on the project.

### Custom component

Shows how much of the working day is left:

```kotlin
// example: custom
import com.intellij.openapi.startup.StartupManager
import com.intellij.openapi.wm.CustomStatusBarWidget
import com.intellij.openapi.wm.StatusBar
import com.intellij.openapi.wm.StatusBarWidget
import com.intellij.openapi.wm.WindowManager
import com.intellij.util.ui.JBUI
import liveplugin.newDisposable
import liveplugin.registerParent
import liveplugin.registerProjectOpenListener
import liveplugin.runLaterOnEdt
import java.time.LocalTime
import javax.swing.JProgressBar
import javax.swing.Timer

class WorkingDay : CustomStatusBarWidget {
    private val progressBar by lazy {
        JProgressBar(9 * 60, 18 * 60).apply {
            preferredSize = JBUI.size(80, 4)
            isOpaque = false
            toolTipText = "The working day is from 9:00 to 18:00"
        }
    }
    private val timer = Timer(60_000) { update() }

    override fun ID() = "Working Day"
    override fun getComponent() = progressBar
    override fun install(statusBar: StatusBar) {
        update()
        timer.start()
    }
    override fun dispose() = timer.stop()

    private fun update() {
        val now = LocalTime.now()
        progressBar.value = now.hour * 60 + now.minute
    }
}

fun addWidget(createWidget: () -> StatusBarWidget) {
    registerProjectOpenListener(pluginDisposable) { project ->
        StartupManager.getInstance(project).runAfterOpened {
            runLaterOnEdt {
                val disposable = newDisposable().registerParent(pluginDisposable, project)
                WindowManager.getInstance().getStatusBar(project)?.addWidget(createWidget(), "before Position", disposable)
            }
        }
    }
}
addWidget { WorkingDay() }
```


### registerWidget

If the widget is the same in all projects and only needs a text, icon or list, you can use `registerWidget`
instead of the `addWidget` function from the examples:

```kotlin
// example: register
import com.intellij.openapi.extensions.LoadingOrder
import com.intellij.openapi.wm.StatusBarWidget
import liveplugin.registerWidget
import java.awt.Component

registerWidget("Hello", pluginDisposable, LoadingOrder.before("Position"), object : StatusBarWidget.TextPresentation {
    override fun getText() = "Hello"
    override fun getTooltipText() = "Widget from a live plugin"
    override fun getAlignment() = Component.CENTER_ALIGNMENT
})
```

**If it shows nothing, update LivePlugin.** In older versions `registerWidget` doesn't work in IntelliJ 2026.1 and later.
There is no error, only a warning in `idea.log` ("Factory is not registered"), because the IDE ignores widget factories
without an id in `plugin.xml`. The same happens if you register a `StatusBarWidgetFactory` yourself.


## Good to know

- **Use a unique `ID()`.** It's used to update and remove the widget.
- **`updateWidget()` can be called from any thread**, but `getText()` and `getIcon()` are called on the UI thread, so they must be fast.
  Calculate the value in background and save it in a field, like in the word count example.
- **Empty text hides the widget.** Use this when there is nothing to show.
- **Create UI components lazily**, e.g. with `by lazy`, because a widget can be created on a background thread.
- **`install()` and `dispose()` are the places to start and stop timers** and other work of the widget.
- **There is one widget object for each project.** Keep values which are the same everywhere outside of the class.
- **Widgets from the examples aren't in the right-click menu of the status bar**, so users can't hide them there.
- **`StatusBar.Info.set()` is only for unimportant messages.** The next message replaces it, e.g. from the IDE.
- **`addWidget()` is marked as internal in IntelliJ**, so it can change in new versions.

## See also

- [Messages and input](Messages.md)
- [Notifications](Notifications.md)
- [Listeners and cleanup](Listeners.md)
- [Status bar widgets](https://plugins.jetbrains.com/docs/intellij/status-bar-widgets.html) in IntelliJ Platform SDK docs
- `StatusBarWidget.kt`, `StatusBar.kt` and `IdeStatusBarImpl.kt` in the IntelliJ source code
