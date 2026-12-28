package moe.shizuku.manager.ext.store

import moe.shizuku.manager.ext.runtime.UiPickerRequest

/** A request outlives a rotation under its open picker, which must not open a second one. */
internal class OpenedPicker {
    private var last: UiPickerRequest? = null

    /** True once for each [request]. */
    fun opens(request: UiPickerRequest): Boolean = (request != last).also { last = request }
}
