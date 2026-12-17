# Inspections and intentions in live plugins

How to highlight problems in code, and add your own items to the `Alt+Enter` popup.
The examples are in Kotlin. They were run in IntelliJ IDEA 2026.3.


## What to use

| | Inspection | Intention |
|---|---|---|
| What it does | finds problems in the whole file and highlights them | offers to change code at the caret |
| How it looks | highlighted code, fixes in the `Alt+Enter` popup | an item in the `Alt+Enter` popup |
| Runs on many files | yes, with `Code → Inspect Code` | no |
| Register with | `registerInspection(...)` | `registerIntention(...)` |
| Extend | `LocalInspectionTool` | `PsiUpdateModCommandAction`, or `IntentionAction` if it doesn't change code |

- If the user should decide when to do it, and nothing is wrong with the code, use an intention.
- If it doesn't depend on the code at the caret, use an [action](Actions.md).
- Both are removed when the plugin is unloaded.
- Both work with parsed code (PSI). For classes of a language, e.g. `KtStringTemplateExpression`,
  add `// depends-on-plugin org.jetbrains.kotlin` (or `com.intellij.java` for Java) to the script.


## Example: inspection with a fix

Finds `TODO` comments without author. It works in all languages because it only uses `PsiComment`.

```kotlin
import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.codeInspection.ProblemsHolder
import com.intellij.modcommand.ModPsiUpdater
import com.intellij.modcommand.PsiUpdateModCommandQuickFix
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiComment
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiElementVisitor
import liveplugin.registerInspection

registerInspection(TodoWithoutAuthorInspection())

val todoWithoutAuthor = Regex("""\bTODO\b(?!\()""")

class TodoWithoutAuthorInspection : LocalInspectionTool() {
    override fun getShortName() = "TodoWithoutAuthor"
    override fun getDisplayName() = "TODO without author"
    override fun getGroupDisplayName() = "Live plugins"
    override fun getStaticDescription() = "Reports TODO comments without author, e.g. <code>TODO fix it</code> instead of <code>TODO(anna) fix it</code>."

    override fun buildVisitor(holder: ProblemsHolder, isOnTheFly: Boolean) = object : PsiElementVisitor() {
        override fun visitComment(comment: PsiComment) {
            val match = todoWithoutAuthor.find(comment.text) ?: return
            val range = TextRange(match.range.first, match.range.last + 1)
            holder.registerProblem(comment, range, "TODO without author", AddAuthorFix())
        }
    }
}

class AddAuthorFix : PsiUpdateModCommandQuickFix() {
    override fun getFamilyName() = "Add author to TODO"

    override fun applyFix(project: Project, element: PsiElement, updater: ModPsiUpdater) {
        val match = todoWithoutAuthor.find(element.text) ?: return
        val offset = element.textRange.startOffset + match.range.last + 1
        updater.document.insertString(offset, "(${System.getProperty("user.name")})")
    }
}
```

- `getShortName()` is the id of the inspection. It must be unique: an inspection with the same id is replaced,
  and then removed when your plugin is unloaded.
- The same id turns the inspection off in code, e.g. `@Suppress("TodoWithoutAuthor")` in Kotlin.
- The description is optional. It's shown in the settings.
- `buildVisitor` is called for each file, and `visit...` functions for each element, every time the code changes.
  Check only the element you are given, and keep it fast.
- To highlight the whole element, use `holder.registerProblem(element, "message", fix)`.


## Settings and open files

- `registerInspection` always turns the inspection on, even if `isEnabledByDefault()` is false.
- Open files are checked again when the inspection is registered and when the plugin is unloaded.
  In older LivePlugin versions old highlighting might stay until the next edit. If so, edit the file or call
  `DaemonCodeAnalyzer.getInstance(project).restart("...")`.
- While the plugin is running, the IDE might save the inspection to the profile of the project.
  It's in `.idea/inspectionProfiles`, which is often in Git, so look out for a line like
  `<inspection_tool class="TodoWithoutAuthor" ... />` before you commit.


## Example: intention which changes code

Changes `"one two three"` into `listOf("one", "two", "three")`.

```kotlin
// depends-on-plugin org.jetbrains.kotlin
import com.intellij.modcommand.ActionContext
import com.intellij.modcommand.ModPsiUpdater
import com.intellij.modcommand.Presentation
import com.intellij.modcommand.PsiUpdateModCommandAction
import liveplugin.registerIntention
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.KtStringTemplateExpression

registerIntention(SplitIntoListIntention().asIntention())

class SplitIntoListIntention : PsiUpdateModCommandAction<KtStringTemplateExpression>(KtStringTemplateExpression::class.java) {
    override fun getFamilyName() = "Split string into listOf()"

    // Null means that the intention isn't available.
    override fun getPresentation(context: ActionContext, element: KtStringTemplateExpression): Presentation? =
        if (element.hasInterpolation() || element.words().size < 2) null
        else Presentation.of("Split into listOf() with ${element.words().size} items")

    // The element is a copy which can be changed without a command or a write lock.
    override fun invoke(context: ActionContext, element: KtStringTemplateExpression, updater: ModPsiUpdater) {
        val items = element.words().joinToString { "\"$it\"" }
        element.replace(KtPsiFactory(context.project).createExpression("listOf($items)"))
    }

    private fun KtStringTemplateExpression.words() =
        entries.joinToString("") { it.text }.split(" ").filter { it.isNotEmpty() }
}
```

- Don't forget `.asIntention()` when registering.
- `getPresentation` decides whether the intention is available and what its text is.
  It's called often, so keep it fast. `getFamilyName` is used as the text if you don't override it.
- `invoke` runs in background **on a copy** of the code. The IDE then applies the difference as one undo step.
  This is also how it gets the preview, so don't do anything else there, e.g. don't show messages.
- To move the caret, select text, start renaming or show a message, use functions of `updater`.
- To use the same class as a fix in an inspection, pass `LocalQuickFix.from(action)` to `registerProblem`.


## Example: intention which doesn't change code

Opens an issue, e.g. `IDEA-12345`, when the caret is on its id. It works in any file.

```kotlin
import com.intellij.codeInsight.intention.IntentionAction
import com.intellij.ide.BrowserUtil
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiFile
import liveplugin.registerIntention

registerIntention(OpenIssueIntention())

class OpenIssueIntention : IntentionAction {
    override fun getText() = "Open issue in browser"
    override fun getFamilyName() = text
    override fun startInWriteAction() = false // Because it doesn't change the file.

    override fun isAvailable(project: Project, editor: Editor?, file: PsiFile?) =
        editor != null && findIssueId(editor) != null

    override fun invoke(project: Project, editor: Editor?, file: PsiFile?) {
        val issueId = findIssueId(editor ?: return) ?: return
        BrowserUtil.browse("https://youtrack.jetbrains.com/issue/$issueId")
    }

    private fun findIssueId(editor: Editor): String? {
        val offset = editor.caretModel.offset
        val line = editor.document.getLineNumber(offset)
        val lineStart = editor.document.getLineStartOffset(line)
        val lineText = editor.document.getText(TextRange(lineStart, editor.document.getLineEndOffset(line)))
        return Regex("""\b[A-Z]+-\d+\b""").findAll(lineText)
            .find { offset - lineStart in it.range.first..it.range.last + 1 }?.value
    }
}
```

- `isAvailable` might be called on any thread and for any file. Return false unless you are sure.
- With `startInWriteAction() = false`, `invoke` can show dialogs and has no preview.
  To change code after a dialog, use `document.executeCommand(project) { ... }`, see [changing code and files](Editing.md).


## Common problems

- **No preview.** Old-style intentions (`IntentionAction`, `PsiElementBaseIntentionAction`) have no preview
  if the class uses functions or variables of the script, because then it has a reference to the script.
  Use `PsiUpdateModCommandAction`.
- **`invoke` of an old-style intention runs without choosing it.** If it starts in a write action,
  the IDE might call it on a copy of the file to make the preview.
- **Not available right after the last character.** `PsiElementBaseIntentionAction` only looks at the element after the caret.
  `PsiUpdateModCommandAction` looks at both sides.
- **Nothing is highlighted while the IDE is indexing.** Add `DumbAware` to the class if it doesn't need indexes,
  i.e. it doesn't search for classes or usages.
- **Nothing is highlighted in another project window.** With several open projects, the IDE only highlights files in the active one.
- **Not in the settings.** Intentions added with `registerIntention` aren't in `Settings → Editor → Intentions`.
  They work, but can't be turned off there.


## See also

- Examples: [Java inspection](../../../plugin-examples/kotlin/java-inspection/plugin.kts),
  [Kotlin inspection](../../../plugin-examples/kotlin/kotlin-inspection/plugin.kts),
  [Java intention](../../../plugin-examples/kotlin/java-intention/plugin.kts)
- [Inspections](https://plugins.jetbrains.com/docs/intellij/code-inspections.html),
  [inspection options](https://plugins.jetbrains.com/docs/intellij/inspection-options.html),
  [intentions](https://plugins.jetbrains.com/docs/intellij/code-intentions.html),
  [ModCommand](https://plugins.jetbrains.com/docs/intellij/mod-command.html) in IntelliJ Platform SDK docs
- [Actions](Actions.md), [changing code and files](Editing.md), [threads and slow work](Threads.md) in live plugins
