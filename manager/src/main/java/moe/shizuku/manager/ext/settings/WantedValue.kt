package moe.shizuku.manager.ext.settings

/** A setting before and after a change that the user is asked about; null is not set. */
internal data class WantedValue(val current: String?, val wanted: String?)
