# Threads and slow work in live plugins

How to keep the IDE responsive, read and change its data safely, and show progress.
The examples are in Kotlin. They were run in IntelliJ IDEA 2026.3.


## Quick version

The IDE has one UI thread, also called EDT (event dispatch thread). While your code runs on it, the IDE is frozen.

```kotlin
import liveplugin.registerAction
import liveplugin.runBackgroundTask
import liveplugin.show

registerAction(id = "Do Slow Work") {
    runBackgroundTask("Doing slow work") {
        Thread.sleep(2000)              // in background, IDE works as usual
        "some result"
    }.thenAccept { result ->
        show("Finished with $result")   // on the UI thread again, so you can update UI here
    }
}
```


## What runs where

| Code | Thread | Can read IDE data | Can change IDE data |
|---|---|---|---|
| `plugin.kts` itself | UI | yes | with a write lock |
| `registerAction { ... }` | UI | yes | with a write lock |
| Swing listeners, `runOnEdt`, `runLaterOnEdt` | UI | yes | with a write lock |
| `runOnEdtWithWriteLock` | UI | yes | yes |
| `runBackgroundTask { ... }` | background | with a read lock | no |
| `runBackgroundTask { ... }.thenAccept { ... }` | UI | yes | with a write lock |

The first row is easy to miss: slow code at the top level of `plugin.kts` freezes the IDE each time the plugin is loaded.

"IDE data" is documents, virtual files, PSI (code structure) and project settings.
Plain `java.io.File`, network and processes don't need locks, but they are slow, so use them in background.


## What is slow

- **Always use background for:** shell commands, network, reading many files, searching the project, `Thread.sleep`.
- **Fine on the UI thread:** reading the current editor, its document, caret and selection, and changing a document.
- Not sure? Use background. If it turns out to be quick, nobody notices.


## Reading

In background, wrap reading of IDE data in `runWithReadLock`:

```kotlin
val text = runWithReadLock { document.text }
```

- Reading without the lock might seem to work, but the data can change while you read it.
  IntelliJ may only report it in the log as `Read access is allowed from inside read-action only`.
- **Keep it short.** The IDE can't change anything while you hold the lock. A read lock held for 1.5 seconds in background
  made a change on the UI thread wait for 1.5 seconds, which is a frozen IDE.
- Get the data you need with the lock, and process it without the lock.
- For long reads, such as searching through PSI, use `ReadAction.nonBlocking`. When the IDE needs to change something,
  it stops your code and runs it again later, so the code must be safe to run several times. See [the example](#long-read).


## Changing

Data can only be changed on the UI thread with a write lock:

| To change | Use |
|---|---|
| text in a file | `document.executeCommand(project) { ... }`, which can be undone, works from any thread |
| text at each caret | `registerEditorAction` |
| other IDE data | `runOnEdtWithWriteLock { ... }` |

Prepare everything before taking the write lock, because nothing else can run while you hold it.


## Switching to the UI thread

- `runLaterOnEdt { ... }` returns immediately and runs the code later. Use it by default.
- `runOnEdt { ... }` waits for the code to finish and returns its result.
  Don't call it inside `runWithReadLock`: if the UI thread is waiting for your lock, they wait for each other forever.
- `show("...")` works from any thread.
- The project might be closed by the time your code runs, so check `project.isDisposed`.


## Errors, cancelling and unloading

**Errors in `runBackgroundTask` are not reported anywhere.** The returned future completes with the error,
and code in `thenAccept` doesn't run. To see what went wrong, add `exceptionally`:

```kotlin
runBackgroundTask("Doing slow work") {
    error("Oops")
}.exceptionally { error ->
    show("Failed: ${error.message}", notificationType = NotificationType.ERROR)
    null
}
```

Errors inside `thenAccept` are not reported, so keep it simple or add `exceptionally` after it.

**Cancelling only works if you check for it.** Users can press "x" next to the progress bar,
but the task continues until it calls `indicator.checkCanceled()`. Call it in loops.
- It throws `ProcessCanceledException`. If you catch all exceptions, rethrow this one.
- Cancelling the future returned from `runBackgroundTask` doesn't stop the task.
- If it can't be cancelled, hide the button with `canBeCancelledInUI = false`.

**Unloading the plugin doesn't stop its tasks.** Cancel them with `pluginDisposable`, as in [the next example](#progress-and-cancelling).


## Examples

### Progress and cancelling

Counts lines in all Kotlin files. Shows progress, and stops if it's cancelled or the plugin is unloaded.

```kotlin
// example: progress
import com.intellij.notification.NotificationType
import com.intellij.openapi.application.ReadAction
import com.intellij.psi.search.FilenameIndex
import com.intellij.psi.search.GlobalSearchScope
import liveplugin.registerAction
import liveplugin.runBackgroundTask
import liveplugin.show
import liveplugin.whenDisposed
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.CancellationException

registerAction(id = "Count Kotlin Lines") { event ->
    val project = event.project ?: return@registerAction

    runBackgroundTask("Counting lines") { indicator ->
        pluginDisposable.whenDisposed { indicator.cancel() }

        // Only get the list of files with the lock.
        val paths = ReadAction.nonBlocking(Callable {
            FilenameIndex.getAllFilesByExt(project, "kt", GlobalSearchScope.projectScope(project)).map { it.path }
        }).inSmartMode(project).executeSynchronously()

        indicator.isIndeterminate = false
        paths.withIndex().sumOf { (i, path) ->
            indicator.checkCanceled()
            indicator.fraction = i.toDouble() / paths.size
            indicator.text2 = path
            File(path).useLines { it.count() }
        }
    }.whenComplete { lines, error ->
        when (error) {
            null                     -> show("Lines: $lines")
            is CancellationException -> {}
            else                     -> show("Failed to count lines: ${error.message}", notificationType = NotificationType.ERROR)
        }
    }
}
```

`inSmartMode` waits until indexing is finished, because `FilenameIndex` doesn't work without indexes.

### Long read

Finds the longest Java or Kotlin function in the current file, without blocking typing.

```kotlin
// example: long-read
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadAction
import com.intellij.psi.PsiNameIdentifierOwner
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.util.concurrency.AppExecutorUtil
import liveplugin.registerAction
import liveplugin.show
import java.util.concurrent.Callable

registerAction(id = "Find Longest Function") { event ->
    val psiFile = event.getData(CommonDataKeys.PSI_FILE) ?: return@registerAction

    ReadAction.nonBlocking(Callable {
        PsiTreeUtil.collectElementsOfType(psiFile, PsiNameIdentifierOwner::class.java)
            .filter { it.javaClass.simpleName in setOf("KtNamedFunction", "PsiMethodImpl") }
            .maxByOrNull { it.textLength }
            ?.let { "${it.name}: ${it.textLength} characters" }
    })
        .expireWith(pluginDisposable) // Stop if the plugin is unloaded.
        .expireWhen { !psiFile.isValid }
        .finishOnUiThread(ModalityState.nonModal()) { show(it ?: "No functions in this file") }
        .submit(AppExecutorUtil.getAppExecutorService())
}
```

### Only the latest result

If work starts on each change, e.g. when another file is opened, an old slow result can arrive after a new one.
Number the requests and ignore all except the last one.

```kotlin
// example: latest
import com.intellij.openapi.fileEditor.FileEditorManagerEvent
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import liveplugin.runBackgroundTask
import liveplugin.runShellCommand
import liveplugin.show
import java.util.concurrent.atomic.AtomicInteger

val lastRequest = AtomicInteger()

project?.messageBus?.connect(pluginDisposable)?.subscribe(
    FileEditorManagerListener.FILE_EDITOR_MANAGER,
    object : FileEditorManagerListener {
        override fun selectionChanged(event: FileEditorManagerEvent) {
            val file = event.newFile ?: return
            val request = lastRequest.incrementAndGet()
            runBackgroundTask("Loading last commit of ${file.name}") {
                runShellCommand("git", "-C", file.parent.path, "log", "-1", "--format=%an: %s", "--", file.name).stdout
            }.thenAccept { commit ->
                if (request == lastRequest.get()) show(commit)
            }
        }
    }
)
```


## See also

- [Threading model](https://plugins.jetbrains.com/docs/intellij/threading-model.html) and
  [background processes](https://plugins.jetbrains.com/docs/intellij/background-processes.html) in IntelliJ Platform SDK docs.
  They recommend coroutines for new plugins. This guide uses simpler functions, which still work and are enough for most live plugins.
- [Actions](Actions.md) and [tool windows](ToolWindows.md) in live plugins
