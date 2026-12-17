# Listeners and cleanup in live plugins

How to react to events in the IDE, and leave nothing behind when the plugin is reloaded.
The examples are in Kotlin. They were run in IntelliJ IDEA 2026.3.


## Quick version

Pass `pluginDisposable` whenever you add something to the IDE:

```kotlin
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileEditor.FileEditorManagerEvent
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import liveplugin.show

ApplicationManager.getApplication().messageBus.connect(pluginDisposable).subscribe(
    FileEditorManagerListener.FILE_EDITOR_MANAGER,
    object : FileEditorManagerListener {
        override fun selectionChanged(event: FileEditorManagerEvent) {
            show("Opened ${event.newFile?.name}")
        }
    }
)
```

`pluginDisposable` is disposed when the plugin is unloaded, and before it's run again.
Without it, the old listener stays, so after three runs each event is handled three times, twice by old code.


## What needs cleanup

| You add | How to clean it up |
|---|---|
| actions, tool windows, inspections etc. with `register...` functions from `liveplugin` | automatic, or pass `pluginDisposable` if there is a `disposable` parameter |
| message bus listener | `messageBus.connect(pluginDisposable)`, not `connect()` |
| listener with `add...Listener(listener, disposable)` | pass `pluginDisposable` |
| extension | `registerExtension(extension, pluginDisposable)` |
| listener without a `disposable` parameter, e.g. in Swing | `pluginDisposable.whenDisposed { component.remove...Listener(listener) }` |
| timer, thread, process, open file | `pluginDisposable.whenDisposed { timer.stop() }` |
| background task | `pluginDisposable.whenDisposed { indicator.cancel() }`, see [threads and slow work](Threads.md) |
| changed IDE setting, or something you removed from the IDE | remember the old value and restore it in `whenDisposed` |

Things which belong only to your own UI don't need cleanup, e.g. a mouse listener on your own panel.

If an API has the same method with and without `disposable`, use the one with it.


## How long it should live

Use the shortest time that makes sense:

| Lives as long as | Use |
|---|---|
| the plugin | `pluginDisposable` |
| the plugin and the project, whichever ends first | `newDisposable().registerParent(pluginDisposable, project)` |
| a tab in a tool window | `content.setDisposer(view)`, see [tool windows](ToolWindows.md) |

- **Don't use `project` or the application alone.** They outlive the plugin, so your code stays after it's unloaded.
- For something that belongs to a project, don't use `pluginDisposable` alone either.
  It works, but keeps the closed project in memory until the plugin is unloaded.
- **Don't write `pluginDisposable.registerParent(project)`.** It means "dispose the plugin with the project",
  so closing one project cleans up the plugin in all of them. Create a new disposable, as in the table.


## All projects or the current one

- `project` is the project in which the plugin was run. It's null when plugins run on IDE start.
- `registerProjectOpenListener(pluginDisposable) { project -> ... }` runs the code for each project which is already open,
  and later for each project you open. Use it for things which should be in every project.
- If you only need events, it's often enough to subscribe once for all projects, see the next section.


## Choosing where to subscribe

There is one message bus for the application and one for each project. If you choose the wrong one, there is no error,
the listener is just never called.

| Event | Listener | Application bus | Project bus |
|---|---|---|---|
| editor tab opened, closed, selected | `FileEditorManagerListener.FILE_EDITOR_MANAGER` | all projects | this project |
| tool window shown, hidden, moved | `ToolWindowManagerListener.TOPIC` | all projects | this project |
| run configuration started, finished | `ExecutionManager.EXECUTION_TOPIC` | all projects | this project |
| files changed on disk or in the IDE | `VirtualFileManager.VFS_CHANGES` | yes | yes, but for files of all projects |
| document saved | `FileDocumentManagerListener.TOPIC` | yes | yes, but for files of all projects |
| action performed | `AnActionListener.TOPIC` | yes | yes, but for all projects |
| theme changed | `LafManagerListener.TOPIC` | yes | **never called** |
| switched to or from the IDE | `ApplicationActivationListener.TOPIC` | yes | **never called** |
| tests started, finished | `SMTRunnerEventsListener.TEST_STATUS` | **never called** | this project |
| indexing started, finished | `DumbService.DUMB_MODE` | **never called** | this project |
| Git repository changed | `GitRepository.GIT_REPO_CHANGE` | **never called** | this project |

For other events, look at the `Topic` in IntelliJ sources:
- `@Topic.AppLevel` events are sent to the application bus, and `@Topic.ProjectLevel` ones to the project bus.
- `BroadcastDirection` says who else gets them: `TO_PARENT` from project to application,
  `TO_CHILDREN` (the default) and `TO_DIRECT_CHILDREN` from application to projects, `NONE` nobody.

For typing in any editor, use `EditorFactory.getInstance().eventMulticaster`, as in [the example](#listener-and-timer).


## Writing a listener

- **Be quick.** The IDE waits for your listener, and some events, such as typing, happen all the time.
  For slow work see [only the latest result](Threads.md#only-the-latest-result).
- Return early if the event isn't interesting.
- Don't do in a listener what causes the same event, e.g. change a document when a document is changed.
- An exception in a message bus listener is reported as an IDE error, and other listeners still run.


## Writing cleanup

- `pluginDisposable.whenDisposed { ... }` runs on the UI thread, so it can change UI directly, but must be quick.
- The last added cleanup runs first, so things are removed in the opposite order to how they were added.
- If one cleanup fails, the rest still run, and the error is reported as an IDE error.
- Add cleanup right after the thing it cleans up. If the script fails in between, there is nothing to undo it.
- After the plugin is unloaded, using `pluginDisposable` as a parent fails with `has already been disposed`.
  This can happen in code which runs later, e.g. after a background task.


## Checking for leftovers

1. Run the plugin three times, and do what it listens to once. If something happens more than once, a listener isn't removed.
2. Unload the plugin and do it again. Nothing should happen.


## Examples

### Events in every project

Shows a message when the Git branch is changed or has a new commit. Git events are only sent to the project bus,
so it subscribes in each project.

```kotlin
// depends-on-plugin Git4Idea
// example: projects
import git4idea.repo.GitRepository
import git4idea.repo.GitRepositoryChangeListener
import git4idea.repo.GitRepositoryManager
import liveplugin.newDisposable
import liveplugin.registerParent
import liveplugin.registerProjectOpenListener
import liveplugin.show
import java.util.concurrent.ConcurrentHashMap

fun stateOf(repository: GitRepository) = "${repository.currentBranchName} ${repository.currentRevision?.take(8)}"

registerProjectOpenListener(pluginDisposable) { project ->
    val lastState = ConcurrentHashMap<GitRepository, String>()
    GitRepositoryManager.getInstance(project).repositories.forEach { lastState[it] = stateOf(it) }
    val disposable = newDisposable().registerParent(pluginDisposable, project)

    project.messageBus.connect(disposable).subscribe(
        GitRepository.GIT_REPO_CHANGE,
        GitRepositoryChangeListener { repository ->
            val state = stateOf(repository)
            // It's null if the repository was found after the project was opened.
            val previous = lastState.put(repository, state)
            if (previous != null && previous != state) show("${repository.root.name}: $previous -> $state")
        }
    )
}
```

### Listener and timer

Counts typed characters in all editors, and shows the count every minute if there were any.

```kotlin
// example: timer
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import liveplugin.show
import liveplugin.whenDisposed
import java.util.concurrent.atomic.AtomicInteger
import javax.swing.Timer

val typed = AtomicInteger()

EditorFactory.getInstance().eventMulticaster.addDocumentListener(object : DocumentListener {
    override fun documentChanged(event: DocumentEvent) {
        if (event.newLength == 1) typed.incrementAndGet()
    }
}, pluginDisposable)

val timer = Timer(60_000) {
    val count = typed.getAndSet(0)
    if (count > 0) show("Typed $count characters")
}
timer.start()
pluginDisposable.whenDisposed { timer.stop() }
```


## See also

- [Disposer](https://plugins.jetbrains.com/docs/intellij/disposers.html),
  [listeners](https://plugins.jetbrains.com/docs/intellij/plugin-listeners.html) and the
  [list of topics](https://plugins.jetbrains.com/docs/intellij/intellij-platform-extension-point-list.html) in IntelliJ Platform SDK docs
- [Actions](Actions.md), [tool windows](ToolWindows.md), [threads and slow work](Threads.md) in live plugins
