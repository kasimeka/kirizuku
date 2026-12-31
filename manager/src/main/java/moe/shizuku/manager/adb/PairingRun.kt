package moe.shizuku.manager.adb

import moe.shizuku.manager.log.Pairing

/** Loads the key, [pair]s with it, and [report]s what came of it. */
internal fun <K> runPairing(
    record: Pairing,
    loadKey: () -> K,
    pair: (K) -> Boolean,
    report: (Result<Boolean>) -> Unit,
) {
    report(
        runCatching(loadKey).mapCatching { key ->
            record.steps.add(KEY_LOADED)
            pair(key)
        }
    )
}
