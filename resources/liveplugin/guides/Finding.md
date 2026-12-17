# Finding files and code in live plugins

How to find files, text, classes, functions and their usages in a project.
The examples are in Kotlin. They were run in IntelliJ IDEA 2026.3.


## Quick version

Opens the test of the current file, e.g. `ParserTest.kt` or `ParserTests.kt` for `Parser.kt`.

```kotlin
// example: quick
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadAction
import com.intellij.psi.search.FilenameIndex
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.util.concurrency.AppExecutorUtil
import liveplugin.openInEditor
import liveplugin.registerAction
import liveplugin.show
import liveplugin.virtualFile
import java.util.concurrent.Callable

registerAction(id = "Open Test of Current File") { event ->
    val project = event.project ?: return@registerAction
    val file = event.virtualFile ?: return@registerAction
    val testNames = listOf("Test", "Tests").map { "${file.nameWithoutExtension}$it.${file.extension}" }

    ReadAction.nonBlocking(Callable {
        testNames.flatMap { FilenameIndex.getVirtualFilesByName(it, GlobalSearchScope.projectScope(project)) }.firstOrNull()
    })
        .inSmartMode(project) // Wait until the IDE finishes indexing.
        .expireWith(pluginDisposable)
        .finishOnUiThread(ModalityState.nonModal()) { testFile ->
            if (testFile == null) show("Didn't find ${testNames.joinToString(" or ")}")
            else project.openInEditor(testFile.path)
        }
        .submit(AppExecutorUtil.getAppExecutorService())
}
```


## What to use

| To find | Use |
|---|---|
| file by exact path | `LocalFileSystem.getInstance().findFileByPath(path)` |
| files or folders by name | `FilenameIndex.getVirtualFilesByName("plugin.xml", scope)` |
| files by extension | `FilenameIndex.getAllFilesByExt(project, "kt", scope)` |
| all files in the project | `ProjectFileIndex.getInstance(project).iterateContent { file -> ...; true }` |
| files with a word | [`PsiSearchHelper`](#text) |
| any text or regex | [`FindInProjectUtil`](#text) |
| Java or Kotlin class by full name | `JavaPsiFacade.getInstance(project).findClass("com.example.Parser", scope)` |
| Java or Kotlin class by short name | `PsiShortNamesCache.getInstance(project).getClassesByName("Parser", scope)` |
| Kotlin function outside of classes | `KotlinTopLevelFunctionFqnNameIndex["com.example.parse", project, scope]` |
| usages | `ReferencesSearch.search(element, scope)` |
| classes which extend a class | `ClassInheritorsSearch.search(psiClass, scope, true)` |
| something in one file | [PSI](#inside-a-file) |

Searching for classes needs a comment at the top of the script: `// depends-on-plugin com.intellij.java` for Java,
and `// depends-on-plugin org.jetbrains.kotlin` for Kotlin.


## Where to search

| Scope | What is in it |
|---|---|
| `GlobalSearchScope.projectScope(project)` | files of the project, without libraries |
| `GlobalSearchScope.allScope(project)` | the project, libraries and JDK |
| `GlobalSearchScopesCore.projectProductionScope(project)` | sources without tests |
| `GlobalSearchScopesCore.projectTestScope(project)` | tests |
| `GlobalSearchScopesCore.directoryScope(project, folder, true)` | a folder with everything inside |
| `LocalSearchScope(psiFile)` | one file, only for usages |

- **Use `projectScope` if you can.** For `plugin.xml` in one project, `projectScope` found 2 files and `allScope` found 80.
- Classes from JDK and libraries are only in `allScope`.
- Excluded folders, e.g. `build`, aren't in any of these scopes. Use paths or `java.io.File` to find files there.


## How to run a search

Searches can take seconds, especially the first ones after the IDE starts. Use `ReadAction.nonBlocking` as in the examples:

- **Don't use `runWithReadLock` for long searches.** The IDE freezes if you type while it holds the lock.
  In one test, the first search for usages took 12 seconds.
- `nonBlocking` stops the search when you type, and starts it again later.
  So inside it only collect results, and show or change things in `finishOnUiThread`.
- **Use `inSmartMode(project)`.** While the IDE is indexing, searching for classes and usages fails with `IndexNotReadyException`.
  With `inSmartMode` it waits. Going through PSI of one file works without waiting.
- If you are already in background, use `.executeSynchronously()` instead of `.submit(...)` to get the result.
- Found elements can become invalid after changes in the code. Check `element.isValid` if you use them later,
  or keep the file and the offset instead.


## Text

`PsiSearchHelper` is quick because it uses an index of words:

```kotlin
val files = ArrayList<PsiFile>()
PsiSearchHelper.getInstance(project).processAllFilesWithWord("registerAction", scope, { files.add(it) }, true)
```

- **It only finds whole words.** `registerAction` is found, but `registerAct` isn't.
- It only looks in code. For other places use `processAllFilesWithWordInComments`, `processAllFilesWithWordInLiterals`
  or `processAllFilesWithWordInText`.
- It can also return files where the word is somewhere else, e.g. in text instead of a comment.
  Check the content of the files, as in the [example](#show-results-in-the-find-tool-window).
- `true` at the end is for case-sensitive search. Return `false` from the function in `{ }` to stop the search.

For anything else, use the same search as `Find in Files`. It's slower, but finds any text and works during indexing.
Run it in `runBackgroundTask` and **without** a read lock, because it takes the lock itself when needed:

```kotlin
fun findText(project: Project, regex: String, fileMask: String): List<UsageInfo> {
    val model = FindModel().apply {
        stringToFind = regex
        isRegularExpressions = true
        isCaseSensitive = true
        isProjectScope = true
        fileFilter = fileMask // E.g. "*.kt,*.java"
    }
    val presentation = FindInProjectUtil.setupProcessPresentation(FindInProjectUtil.setupViewPresentation(model))
    val result = Collections.synchronizedList(ArrayList<UsageInfo>())
    FindInProjectUtil.findUsages(model, project, { result.add(it) }, presentation)
    return result
}
```

Each `UsageInfo` has `virtualFile` and `segment` with offsets of the text. Reading them needs a read lock.


## Inside a file

PSI is the code of a file as a tree. To see it, use `Tools → View PSI Structure of Current File`
(it might need [internal mode](https://plugins.jetbrains.com/docs/intellij/enabling-internal.html)) or the `PsiViewer` plugin.

| To get | Use |
|---|---|
| PSI of a file | `event.psiFile`, `PsiManager.getInstance(project).findFile(virtualFile)` |
| element at the caret | `psiFile.findElementAt(editor.caretModel.offset)` |
| what the name at the caret means, e.g. a function | `event.psiElement` |
| function or class around an element | `element.parentOfType<KtNamedFunction>()` |
| everything of one type inside | `PsiTreeUtil.findChildrenOfType(psiFile, KtNamedFunction::class.java)` |
| only direct children | `PsiTreeUtil.getChildrenOfTypeAsList(psiFile, KtNamedFunction::class.java)` |
| what a reference points to | `psiFile.findReferenceAt(offset)?.resolve()` |
| line number | `document.getLineNumber(element.textOffset) + 1` |

- `findElementAt` returns the smallest piece of code, e.g. a name or a bracket. Use `parentOfType` to go up.
- **If the caret is right after a name, `findElementAt` returns the next element**, e.g. `(`. Try `offset - 1` too.
- Java and Kotlin have different PSI classes, e.g. `PsiMethod` and `KtNamedFunction`.
  `JavaPsiFacade` returns Kotlin classes wrapped as Java ones. Use `navigationElement` to get the Kotlin code.


## Examples

### Show results in the Find tool window

Finds comments with a word, and shows them like `Find Usages`.

```kotlin
// example: comments
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.ui.Messages
import com.intellij.psi.PsiComment
import com.intellij.psi.PsiFile
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.PsiSearchHelper
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.usageView.UsageInfo
import com.intellij.usages.*
import com.intellij.util.concurrency.AppExecutorUtil
import liveplugin.registerAction
import liveplugin.show
import java.util.concurrent.Callable

registerAction(id = "Find Word in Comments") { event ->
    val project = event.project ?: return@registerAction
    val word = Messages.showInputDialog(project, "Word:", "Find in Comments", null, "TODO", null) ?: return@registerAction

    ReadAction.nonBlocking(Callable {
        val files = ArrayList<PsiFile>()
        PsiSearchHelper.getInstance(project).processAllFilesWithWordInComments(
            word, GlobalSearchScope.projectScope(project)
        ) { files.add(it) }
        files.flatMap { PsiTreeUtil.findChildrenOfType(it, PsiComment::class.java) }
            .filter { word in it.text }
            .map { UsageInfo2UsageAdapter(UsageInfo(it)) }
            .toTypedArray<Usage>()
    })
        .inSmartMode(project)
        .expireWith(pluginDisposable)
        .finishOnUiThread(ModalityState.nonModal()) { usages ->
            if (usages.isEmpty()) show("No comments with '$word'")
            else {
                val presentation = UsageViewPresentation().apply { tabText = "Comments with '$word'" }
                UsageViewManager.getInstance(project).showUsages(UsageTarget.EMPTY_ARRAY, usages, presentation)
            }
        }
        .submit(AppExecutorUtil.getAppExecutorService())
}
```

### Find functions without usages

Looks for usages of each Kotlin function in the current file.

```kotlin
// example: unused
// depends-on-plugin org.jetbrains.kotlin
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadAction
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.util.concurrency.AppExecutorUtil
import liveplugin.psiFile
import liveplugin.registerAction
import liveplugin.show
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtNamedFunction
import java.util.concurrent.Callable

registerAction(id = "Find Functions without Usages") { event ->
    val project = event.project ?: return@registerAction
    val psiFile = event.psiFile ?: return@registerAction

    ReadAction.nonBlocking(Callable {
        PsiTreeUtil.findChildrenOfType(psiFile, KtNamedFunction::class.java)
            .filter { it.name != null && !it.hasModifier(KtTokens.OVERRIDE_KEYWORD) }
            .filter { ReferencesSearch.search(it, GlobalSearchScope.projectScope(project)).findFirst() == null }
            .map { it.name }
    })
        .inSmartMode(project)
        .expireWith(pluginDisposable)
        .expireWhen { !psiFile.isValid }
        .finishOnUiThread(ModalityState.nonModal()) { names ->
            show(if (names.isEmpty()) "All functions are used" else "Not used: ${names.joinToString()}")
        }
        .submit(AppExecutorUtil.getAppExecutorService())
}
```

- `findFirst()` stops at the first usage, so it's quicker than `findAll()`.
- No usages doesn't always mean that the code isn't used. It can be called by a framework, with reflection or from other projects.
  Usages in `.kts` scripts might not be found either.


## See also

- [PSI](https://plugins.jetbrains.com/docs/intellij/psi.html) and
  [indexes](https://plugins.jetbrains.com/docs/intellij/indexing-and-psi-stubs.html) in IntelliJ Platform SDK docs
- [Threads and slow work](Threads.md), [changing code and files](Editing.md),
  [inspections and intentions](Inspections.md) in live plugins
