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
import com.intellij.psi.PsiField
import com.intellij.psi.PsiMember
import com.intellij.psi.PsiMethod
import org.jetbrains.uast.UCallExpression
import org.jetbrains.uast.UElement
import org.jetbrains.uast.UReferenceExpression
import org.jetbrains.uast.getContainingUFile

/** Logging that does not go through the log slice: android.util.Log, println and System.out/err. */
class DirectLoggingDetector : Detector(), SourceCodeScanner {

    override fun getApplicableMethodNames(): List<String> =
        listOf("v", "d", "i", "w", "e", "wtf", "println", "print", "getStackTraceString")

    override fun getApplicableReferenceNames(): List<String> = STREAMS.toList()

    override fun visitMethodCall(context: JavaContext, node: UCallExpression, method: PsiMethod) {
        val owner = ownerOf(method)
        val android = owner == "android.util.Log"
        val print = owner in PRINT_OWNERS && method.name.startsWith("print")
        if ((android || print) && !inLogSlice(node)) context.report(ISSUE, node, context.getLocation(node), MESSAGE)
    }

    override fun visitReference(context: JavaContext, reference: UReferenceExpression, referenced: PsiElement) {
        if (referenced is PsiField && ownerOf(referenced) == "java.lang.System" && !inLogSlice(reference)) {
            context.report(ISSUE, reference, context.getLocation(reference), MESSAGE)
        }
    }

    companion object {
        @JvmField
        val ISSUE: Issue =
            Issue.create(
                id = "DirectLogging",
                briefDescription = "Logging outside the log slice",
                explanation =
                    "kirizuku logs only through `moe.shizuku.manager.log.Log`, and its server, user services and " +
                        "stub app through `kirizuku.log.Log`; each stores or mirrors every record in one format. " +
                        "`android.util.Log`, `println` and `System.out`/`System.err` bypass the store and the record " +
                        "format.",
                category = Category.CORRECTNESS,
                priority = 8,
                severity = Severity.ERROR,
                implementation = Implementation(DirectLoggingDetector::class.java, Scope.JAVA_FILE_SCOPE),
            )

        private const val LOG_SLICE = "moe.shizuku.manager.log"

        private const val MESSAGE = "Log through `moe.shizuku.manager.log.Log`, or `kirizuku.log.Log` outside the app"

        private val PRINT_OWNERS = setOf("kotlin.io.ConsoleKt", "java.io.PrintStream")

        private val STREAMS = setOf("out", "err")

        private fun ownerOf(member: PsiMember): String? = member.containingClass?.qualifiedName

        private fun inLogSlice(element: UElement): Boolean {
            val name = element.getContainingUFile()?.packageName.orEmpty()
            return name == LOG_SLICE || name.startsWith("$LOG_SLICE.")
        }
    }
}
