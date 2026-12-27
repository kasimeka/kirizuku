package kirizuku.lint

import com.android.tools.lint.detector.api.Category
import com.android.tools.lint.detector.api.Detector
import com.android.tools.lint.detector.api.Implementation
import com.android.tools.lint.detector.api.Issue
import com.android.tools.lint.detector.api.JavaContext
import com.android.tools.lint.detector.api.Scope
import com.android.tools.lint.detector.api.Severity
import com.android.tools.lint.detector.api.SourceCodeScanner
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiMethod
import org.jetbrains.uast.UCallExpression
import org.jetbrains.uast.UElement
import org.jetbrains.uast.UReferenceExpression
import org.jetbrains.uast.getContainingUFile

/** Storage opened by name rather than through its declaration, which a backup would not know of. */
class UndeclaredStorageDetector : Detector(), SourceCodeScanner {

    override fun getApplicableMethodNames(): List<String> = OPENERS

    override fun getApplicableReferenceNames(): List<String> = PROPERTIES

    override fun visitMethodCall(context: JavaContext, node: UCallExpression, method: PsiMethod) =
        check(context, node, method)

    override fun visitReference(context: JavaContext, reference: UReferenceExpression, referenced: PsiElement) {
        if (referenced is PsiMethod) check(context, reference, referenced)
    }

    private fun check(context: JavaContext, element: UElement, method: PsiMethod) {
        val inStorage = element.getContainingUFile()?.packageName == STORAGE
        if (!inStorage && context.evaluator.isMemberInSubClassOf(method, "android.content.Context", false)) {
            context.report(ISSUE, element, context.getLocation(element), MESSAGE)
        }
    }

    companion object {
        @JvmField
        val ISSUE: Issue =
            Issue.create(
                id = "UndeclaredStorage",
                briefDescription = "Storage that no backup knows of",
                explanation =
                    "What the app stores is declared as a `StoredItem` and opened through it. A file or a " +
                        "preferences file opened by name is missing from backups, and is lost in a move to another " +
                        "package id.",
                category = Category.CORRECTNESS,
                priority = 8,
                severity = Severity.ERROR,
                implementation = Implementation(UndeclaredStorageDetector::class.java, Scope.JAVA_FILE_SCOPE),
            )

        private const val STORAGE = "moe.shizuku.manager.storage"

        private const val MESSAGE = "Declare a `StoredPreferences` or `StoredFiles`, and open that"

        private val OPENERS =
            listOf(
                "getSharedPreferences",
                "getFilesDir",
                "getNoBackupFilesDir",
                "getDir",
                "getExternalFilesDir",
                "getExternalFilesDirs",
                "openFileOutput",
                "openOrCreateDatabase",
            )

        private val PROPERTIES = listOf("filesDir", "noBackupFilesDir")
    }
}
