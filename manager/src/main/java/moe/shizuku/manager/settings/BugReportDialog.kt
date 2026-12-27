package moe.shizuku.manager.settings

import android.app.AlertDialog
import android.app.Dialog
import android.app.NotificationManager
import android.content.Context
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.launch
import moe.shizuku.manager.R
import moe.shizuku.manager.databinding.BugReportDialogBinding
import moe.shizuku.manager.ktx.applyTemplateArgs
import moe.shizuku.manager.ktx.asLink
import moe.shizuku.manager.utils.CustomTabsHelper
import moe.shizuku.manager.utils.EnvironmentUtils
import moe.shizuku.manager.utils.shareAppLog
import moe.shizuku.manager.worker.AdbStartWorker

private const val ISSUES_NEW = "https://github.com/kasimeka/kirizuku/issues/new/choose"

fun showBugReportDialog(activity: ComponentActivity, onDismiss: () -> Unit): Dialog {
    val binding = BugReportDialogBinding.inflate(activity.layoutInflater)
    val updateLink =
        activity
            .getString(R.string.bug_report_dialog_link_update)
            .asLink("https://github.com/kasimeka/kirizuku/releases/latest")
    val wikiLink =
        activity
            .getString(R.string.bug_report_dialog_link_wiki)
            .asLink("https://github.com/kasimeka/kirizuku/wiki/Troubleshooting")
    val issuesLink =
        activity.getString(R.string.bug_report_dialog_link_issues).asLink("https://github.com/kasimeka/kirizuku/issues")

    binding.apply {
        updateText.applyTemplateArgs(updateLink)
        wikiText.applyTemplateArgs(wikiLink)
        issuesText.applyTemplateArgs(issuesLink)
        methodText.applyTemplateArgs("GitHub")
        shareLog.setOnClickListener { shareLog(activity) }
    }

    val builder = AlertDialog.Builder(activity)
    lateinit var dialog: AlertDialog
    if (EnvironmentUtils.isWatch()) {
        val root =
            buildWatchBugReportView(activity, binding, onCancel = { dialog.dismiss() }) {
                CustomTabsHelper.launchUrlOrCopy(activity, ISSUES_NEW)
                dialog.dismiss()
            }
        dialog = builder.setView(root).create()
        dialog.setOnShowListener {
            val metrics = activity.resources.displayMetrics
            dialog.window?.setLayout(metrics.widthPixels, metrics.heightPixels)
        }
    } else {
        dialog =
            builder
                .setTitle(R.string.settings_report_bug)
                .setView(binding.root)
                .setPositiveButton("GitHub") { _, _ -> CustomTabsHelper.launchUrlOrCopy(activity, ISSUES_NEW) }
                .setNeutralButton(android.R.string.cancel) { d, _ -> d.cancel() }
                .create()
    }

    dialog.setOnCancelListener {
        val nm = activity.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.cancel(AdbStartWorker.NOTIFICATION_ID)
    }
    dialog.setOnDismissListener { onDismiss() }
    dialog.show()
    return dialog
}

private const val EDGE_DP = 32
private const val TOP_DP = 24
private const val TITLE_GAP_DP = 8
private const val BUTTON_TEXT_SP = 14f
private const val BUTTON_PADDING_DP = 12
private const val BUTTON_HEIGHT_DP = 40
private const val BUTTON_GAP_DP = 4

private fun buildWatchBugReportView(
    context: Context,
    binding: BugReportDialogBinding,
    onCancel: () -> Unit,
    onGithub: () -> Unit,
): LinearLayout {
    fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()
    val root =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(EDGE_DP), dp(TOP_DP), dp(EDGE_DP), dp(EDGE_DP))
        }
    val titleView =
        TextView(context).apply {
            setText(R.string.settings_report_bug)
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleMedium)
        }
    root.addView(
        titleView,
        LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
            .apply { bottomMargin = dp(TITLE_GAP_DP) },
    )
    binding.root.setPadding(0, 0, 0, 0)
    (binding.root.getChildAt(0) as LinearLayout).setPadding(0, 0, 0, 0)
    root.addView(binding.root, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
    val actions =
        LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
    fun actionButton(label: CharSequence, onClick: () -> Unit) =
        MaterialButton(context).apply {
            text = label
            textSize = BUTTON_TEXT_SP
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            setPadding(dp(BUTTON_PADDING_DP), 0, dp(BUTTON_PADDING_DP), 0)
            layoutParams =
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(BUTTON_HEIGHT_DP)).apply {
                    marginStart = dp(BUTTON_GAP_DP)
                }
            setOnClickListener { onClick() }
        }
    actions.addView(actionButton(context.getString(android.R.string.cancel), onCancel))
    actions.addView(actionButton("GitHub", onGithub))
    root.addView(actions)
    return root
}

private fun shareLog(activity: ComponentActivity) {
    activity.lifecycleScope.launch {
        if (!shareAppLog(activity)) {
            Toast.makeText(activity, R.string.log_share_failed, Toast.LENGTH_SHORT).show()
        }
    }
}
