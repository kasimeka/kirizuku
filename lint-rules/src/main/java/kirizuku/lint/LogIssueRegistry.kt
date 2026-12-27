package kirizuku.lint

import com.android.tools.lint.client.api.IssueRegistry
import com.android.tools.lint.client.api.Vendor
import com.android.tools.lint.detector.api.CURRENT_API
import com.android.tools.lint.detector.api.Issue

class LogIssueRegistry : IssueRegistry() {

    override val issues: List<Issue> =
        listOf(DirectLoggingDetector.ISSUE, ButtonTooltipDetector.ISSUE, UndeclaredStorageDetector.ISSUE)

    override val api: Int = CURRENT_API

    override val vendor: Vendor = Vendor("kirizuku", "kirizuku", "https://github.com/kasimeka/kirizuku/issues", null)
}
