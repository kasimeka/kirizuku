package moe.shizuku.manager.toolbox.activities

import moe.shizuku.manager.storage.Keeping
import moe.shizuku.manager.storage.KeyRule

/** Apart from [Activities], which cannot be loaded without Android. */
internal val ACTIVITIES_KEY_RULES: List<KeyRule> =
    listOf(KeyRule.Keys(setOf(Activities.PREF_BACKUP), Keeping.MOMENTARY))
