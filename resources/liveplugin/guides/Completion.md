# Code completion in live plugins

How to add your own suggestions to the list which the IDE shows while you type.
The examples are in Kotlin. They were run in IntelliJ IDEA 2026.3.


## Quick version

Type `tod` and choose `today` to insert the current date. It works in all languages and in text files.

```kotlin
// example: quick
import com.intellij.codeInsight.completion.CompletionContributor
import com.intellij.codeInsight.completion.CompletionContributorEP
import com.intellij.codeInsight.completion.CompletionParameters
import com.intellij.codeInsight.completion.CompletionResultSet
import com.intellij.codeInsight.lookup.LookupElementBuilder
import com.intellij.openapi.extensions.DefaultPluginDescriptor
import com.intellij.openapi.extensions.LoadingOrder
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.project.DumbAware
import java.time.LocalDate

class DateContributor : CompletionContributor(), DumbAware {
    override fun fillCompletionVariants(parameters: CompletionParameters, result: CompletionResultSet) {
        val today = LocalDate.now()
        mapOf("yesterday" to today.minusDays(1), "today" to today, "tomorrow" to today.plusDays(1)).forEach { (name, date) ->
            result.addElement(
                LookupElementBuilder.create(name)
                    .withTailText(" $date", true)
                    .withInsertHandler { context, _ ->
                        context.document.replaceString(context.startOffset, context.tailOffset, date.toString())
                    }
            )
        }
    }
}

val descriptor = DefaultPluginDescriptor(PluginId.getId("LivePlugin"), DateContributor::class.java.classLoader)
CompletionContributor.EP.point.registerExtension(
    CompletionContributorEP("any", DateContributor::class.java.name, descriptor), LoadingOrder.FIRST, pluginDisposable
)
```

- **`"any"`** means all languages. Use a language id, e.g. `"JAVA"`, `"kotlin"` or `"TEXT"`, to add suggestions only there.
- **`LoadingOrder.FIRST`** runs your code before other contributors. Any of them can stop the ones after it.
- **`DumbAware`** makes it work while the IDE is indexing. Leave it out if your code searches for classes or usages.
- Running the plugin again replaces the old suggestions, and unloading the plugin removes them.


## The class can't use script variables

The IDE creates the contributor itself, from the class name. If the class uses a variable or a function of the script
(including `project` and `pluginDisposable`), the plugin runs without errors, but there are no suggestions.
The error only appears later in the IDE log: `Cannot create class Plugin$DateContributor`.

Keep everything the class needs inside it, or in an `object` as in the example below.


## Creating suggestions

`LookupElementBuilder.create("text")` is a suggestion which inserts its text. Add to it:

| Function                              | What it does                                                     |
|---------------------------------------|------------------------------------------------------------------|
| `.withTailText(" text", true)`        | Grey text right after the name                                   |
| `.withTypeText("text")`               | Text on the right side of the list                               |
| `.withIcon(AllIcons.General.User)`    | Icon                                                             |
| `.withPresentableText("text")`        | Show this text in the list instead of the inserted one           |
| `.withLookupString("other")`          | Also find the suggestion by this text                            |
| `.bold()`                             | Bold name                                                        |
| `.withInsertHandler { context, _ -> }`| Change the document after the suggestion is inserted             |

In the insert handler, the inserted text is between `context.startOffset` and `context.tailOffset`.
It already runs as one undoable change, so you don't need a write action.

To move a suggestion up, use `PrioritizedLookupElement.withPriority(element, 100.0)`.


## Example: names of Git authors after "@"

Type `@` to choose from people who made the last 1000 commits in the project.

```kotlin
// example: names
import com.intellij.codeInsight.AutoPopupController
import com.intellij.codeInsight.completion.CompletionContributor
import com.intellij.codeInsight.completion.CompletionContributorEP
import com.intellij.codeInsight.completion.CompletionParameters
import com.intellij.codeInsight.completion.CompletionResultSet
import com.intellij.codeInsight.editorActions.TypedHandlerDelegate
import com.intellij.codeInsight.lookup.LookupElementBuilder
import com.intellij.icons.AllIcons
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.extensions.DefaultPluginDescriptor
import com.intellij.openapi.extensions.LoadingOrder
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiFile
import liveplugin.registerProjectOpenListener
import liveplugin.runBackgroundTask
import liveplugin.runShellCommand
import java.util.concurrent.ConcurrentHashMap

object Authors {
    val namesByProject = ConcurrentHashMap<String, List<String>>()
}

class AuthorContributor : CompletionContributor(), DumbAware {
    override fun fillCompletionVariants(parameters: CompletionParameters, result: CompletionResultSet) {
        val document = parameters.editor.document
        val lineStart = document.getLineStartOffset(document.getLineNumber(parameters.offset))
        val textBeforeCaret = document.charsSequence.subSequence(lineStart, parameters.offset).toString()
        val prefix = Regex("@(\\w*)$").find(textBeforeCaret)?.groupValues?.get(1) ?: return

        val names = Authors.namesByProject[parameters.editor.project?.locationHash] ?: return
        result.withPrefixMatcher(prefix).caseInsensitive()
            .addAllElements(names.map { LookupElementBuilder.create(it).withIcon(AllIcons.General.User) })
        result.stopHere() // Don't show other suggestions.
    }
}

// Show suggestions after typing "@". By default, they are only shown after letters.
class AtSignHandler : TypedHandlerDelegate() {
    override fun checkAutoPopup(charTyped: Char, project: Project, editor: Editor, file: PsiFile): TypedHandlerDelegate.Result {
        if (charTyped != '@') return TypedHandlerDelegate.Result.CONTINUE
        AutoPopupController.getInstance(project).scheduleAutoPopup(editor)
        return TypedHandlerDelegate.Result.STOP
    }
}

registerProjectOpenListener(pluginDisposable) { project ->
    val path = project.basePath ?: return@registerProjectOpenListener
    runBackgroundTask("Loading Git authors") {
        val output = runShellCommand("git", "-C", path, "log", "--format=%an", "-n", "1000").stdout
        Authors.namesByProject[project.locationHash] = output.lines().filter { it.isNotBlank() }.distinct()
    }
}

val descriptor = DefaultPluginDescriptor(PluginId.getId("LivePlugin"), AuthorContributor::class.java.classLoader)
CompletionContributor.EP.point.registerExtension(
    CompletionContributorEP("any", AuthorContributor::class.java.name, descriptor), LoadingOrder.FIRST, pluginDisposable
)
TypedHandlerDelegate.EP_NAME.point.registerExtension(AtSignHandler(), pluginDisposable)
```

- **Suggestions are filtered by the text before the caret.** The IDE finds this text itself, which is usually the current word.
  If it isn't what you need, use `result.withPrefixMatcher(prefix)`.
- **The case of the first letter matters** by default, so `dmi` doesn't find `Dmitry`. Use `caseInsensitive()` to change it.
- **The list only opens by itself after letters, digits and `_`.** For other characters, add a `TypedHandlerDelegate`.
- **Don't run commands or network requests in `fillCompletionVariants`.** It runs on each completion and holds a read lock,
  so slow code there can freeze typing. Load the data in advance, as in the example.


## Using the code around the caret

| Code                                   | Result                                                       |
|----------------------------------------|--------------------------------------------------------------|
| `parameters.position`                  | Element at the caret, in a copy of the file                  |
| `parameters.originalFile`              | The real file                                                |
| `parameters.offset`                    | Position of the caret                                        |
| `parameters.editor`                    | The editor                                                   |
| `parameters.isAutoPopup`               | `true` if the list opens by itself, not by the shortcut      |

The IDE adds the text `IntellijIdeaRulezzz` at the caret in the copy, so that there is always an element there.
Don't be surprised to see it in `parameters.position.text`.


## If there are no suggestions

- Look for `Cannot create class` in the IDE log.
- Use the `Basic` completion shortcut. If it works, only the automatic list is missing: the IDE doesn't open it in power save mode,
  and some languages don't open it in strings or comments.
- If there is only one suggestion, the shortcut inserts it without showing the list.
- The list closes as soon as the IDE isn't the active application. This matters if you test plugins with an AI agent.


## See also

- [Code completion](https://plugins.jetbrains.com/docs/intellij/code-completion.html) in IntelliJ Platform SDK docs
- [Highlights and hints](Highlighting.md), [changing code](Editing.md), [finding code](Finding.md),
  [threads](Threads.md) in live plugins
