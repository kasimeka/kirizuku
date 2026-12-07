package moe.shizuku.manager.ui.component

import android.content.pm.PackageInfo
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import moe.shizuku.manager.R
import moe.shizuku.manager.utils.UserHandleCompat

/**
 * Lists span every user (work profile, Secure Folder), so the package name alone repeats and LazyColumn would throw.
 */
fun appRowKey(packageName: String, uid: Int): String = "$packageName#$uid"

fun PackageInfo.rowKey(): String = appRowKey(packageName, applicationInfo?.uid ?: 0)

/** Null for the reader's own user; a list spanning users must say which copy a row's switch is for. */
fun otherUserId(uid: Int, myUserId: Int): Int? = UserHandleCompat.getUserId(uid).takeIf { it != myUserId }

@Composable
fun PackageInfo.packageLine(): String {
    val other = otherUserId(applicationInfo?.uid ?: 0, UserHandleCompat.myUserId())
    return if (other == null) packageName else "$packageName  \u00b7  " + stringResource(R.string.app_row_user, other)
}
