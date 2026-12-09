package kirizuku.lint;

import com.android.tools.lint.detector.api.Category;
import com.android.tools.lint.detector.api.Detector;
import com.android.tools.lint.detector.api.Implementation;
import com.android.tools.lint.detector.api.Issue;
import com.android.tools.lint.detector.api.JavaContext;
import com.android.tools.lint.detector.api.Scope;
import com.android.tools.lint.detector.api.Severity;
import com.android.tools.lint.detector.api.SourceCodeScanner;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiField;
import com.intellij.psi.PsiMember;
import com.intellij.psi.PsiMethod;
import java.util.List;
import java.util.Set;
import org.jetbrains.uast.UCallExpression;
import org.jetbrains.uast.UElement;
import org.jetbrains.uast.UFile;
import org.jetbrains.uast.UReferenceExpression;
import org.jetbrains.uast.UastUtils;

/** Logging that does not go through the log slice: android.util.Log, println and System.out/err. */
public final class DirectLoggingDetector extends Detector implements SourceCodeScanner {

    public static final Issue ISSUE =
            Issue.create(
                    "DirectLogging",
                    "Logging outside the log slice",
                    "kirizuku logs only through `moe.shizuku.manager.log.Log`, and its server through "
                            + "`kirizuku.log.Log`; each stores every record and mirrors it to logcat. "
                            + "`android.util.Log`, `println` and `System.out`/`System.err` bypass the store and the "
                            + "record format.",
                    Category.CORRECTNESS,
                    8,
                    Severity.ERROR,
                    new Implementation(DirectLoggingDetector.class, Scope.JAVA_FILE_SCOPE));

    private static final String LOG_SLICE = "moe.shizuku.manager.log";

    private static final String MESSAGE =
            "Log through `moe.shizuku.manager.log.Log`, or `kirizuku.log.Log` in the server";

    private static final Set<String> PRINT_OWNERS = Set.of("kotlin.io.ConsoleKt", "java.io.PrintStream");

    private static final Set<String> STREAMS = Set.of("out", "err");

    @Override
    public List<String> getApplicableMethodNames() {
        return List.of("v", "d", "i", "w", "e", "wtf", "println", "print", "getStackTraceString");
    }

    @Override
    public List<String> getApplicableReferenceNames() {
        return List.copyOf(STREAMS);
    }

    @Override
    public void visitMethodCall(JavaContext context, UCallExpression node, PsiMethod method) {
        String owner = ownerOf(method);
        boolean android = "android.util.Log".equals(owner);
        boolean print = PRINT_OWNERS.contains(owner) && method.getName().startsWith("print");
        if ((android || print) && !inLogSlice(node)) {
            context.report(ISSUE, node, context.getLocation(node), MESSAGE);
        }
    }

    @Override
    public void visitReference(JavaContext context, UReferenceExpression reference, PsiElement referenced) {
        if (referenced instanceof PsiField
                && "java.lang.System".equals(ownerOf((PsiField) referenced))
                && !inLogSlice(reference)) {
            context.report(
                    ISSUE, reference, context.getLocation(reference), MESSAGE);
        }
    }

    private static String ownerOf(PsiMember member) {
        PsiClass owner = member.getContainingClass();
        return owner == null ? null : owner.getQualifiedName();
    }

    private static boolean inLogSlice(UElement element) {
        UFile file = UastUtils.getContainingUFile(element);
        String name = file == null ? "" : file.getPackageName();
        return name.equals(LOG_SLICE) || name.startsWith(LOG_SLICE + ".");
    }
}
