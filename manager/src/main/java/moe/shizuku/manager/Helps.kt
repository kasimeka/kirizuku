package moe.shizuku.manager

import moe.shizuku.manager.utils.MultiLocaleEntity

object Helps {

    val ADB =
        MultiLocaleEntity(
            "zh-CN" to "https://shizuku.rikka.app/zh-hans/guide/setup/",
            "zh-TW" to "https://shizuku.rikka.app/zh-hant/guide/setup/",
            "en" to "https://shizuku.rikka.app/guide/setup/",
        )

    val KISH = MultiLocaleEntity("en" to "https://github.com/kasimeka/kirizuku-api#kish")
}
