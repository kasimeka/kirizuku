package moe.shizuku.manager.ui.screen

import moe.shizuku.manager.log.StartTrigger

/** What was tapped to get to the page about root, and so what its button does. */
enum class RootPick(internal val becomesMethod: Boolean, internal val starts: StartTrigger?) {
    /** The start method in Settings. */
    METHOD(becomesMethod = true, starts = null),

    /** One start from Home. */
    START(becomesMethod = false, starts = StartTrigger.HOME_METHOD),
    SETUP(becomesMethod = true, starts = StartTrigger.SETUP_ROOT),
}
