package kirizuku.lint;

import com.android.tools.lint.client.api.IssueRegistry;
import com.android.tools.lint.client.api.Vendor;
import com.android.tools.lint.detector.api.ApiKt;
import com.android.tools.lint.detector.api.Issue;
import java.util.List;

public final class LogIssueRegistry extends IssueRegistry {

    @Override
    public List<Issue> getIssues() {
        return List.of(DirectLoggingDetector.ISSUE);
    }

    @Override
    public int getApi() {
        return ApiKt.CURRENT_API;
    }

    @Override
    public Vendor getVendor() {
        return new Vendor("kirizuku", "kirizuku", "https://github.com/kasimeka/kirizuku/issues", null);
    }
}
