package androidx.compose.material.icons.automirrored.outlined

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.vendoredIcon
import androidx.compose.ui.graphics.vector.ImageVector
import moe.shizuku.manager.R

private var _ic_mi_automirrored_outlined_receipt_long: ImageVector? = null
val Icons.AutoMirrored.Outlined.ReceiptLong: ImageVector
    get() =
        _ic_mi_automirrored_outlined_receipt_long
            ?: vendoredIcon(
                    R.drawable.ic_mi_automirrored_outlined_receipt_long,
                    "ic_mi_automirrored_outlined_receipt_long",
                )
                .also { _ic_mi_automirrored_outlined_receipt_long = it }
