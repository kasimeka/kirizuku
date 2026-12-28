package moe.shizuku.manager.move

import kotlinx.serialization.Serializable
import moe.shizuku.manager.storage.Refusal
import moe.shizuku.manager.utils.UpdateHelper

/** The app that takes this one's place, from a release with a [MoveMarker]. */
@Serializable
data class NewApp(
    val packageName: String,
    val versionName: String,
    val apkName: String,
    val sha256: String,
    val url: String,
    val sizeBytes: Long?,
)

/** In the order they happen. */
enum class MoveStep {
    OFFERED,
    DOWNLOADING,
    INSTALLING,
    HANDING_OVER,
    SETTING_UP,
    /** The new app has all of it. */
    CONFIRMED,
    /** Until this app is gone. */
    REMOVING,
}

@Serializable
sealed interface MoveProblem {
    @Serializable data object NotDownloaded : MoveProblem

    /** Not the app that was signed for, or not signed like this one. */
    @Serializable data object WrongApk : MoveProblem

    @Serializable data class NotInstalled(val message: String?) : MoveProblem

    @Serializable data object NoAnswer : MoveProblem

    @Serializable data class Refused(val why: Refusal) : MoveProblem

    /** Names of stored items. */
    @Serializable data class Missing(val items: Set<String>) : MoveProblem
}

@Serializable
sealed interface MoveStage {
    val step: MoveStep

    @Serializable data class Doing(override val step: MoveStep) : MoveStage

    /** This app is as it was, and the step can be tried again. */
    @Serializable
    data class Failed(override val step: MoveStep, val problem: MoveProblem) : MoveStage {
        init {
            require(step < MoveStep.CONFIRMED) { "$step cannot fail" }
        }
    }
}

@Serializable data class Move(val app: NewApp, val stage: MoveStage = MoveStage.Doing(MoveStep.OFFERED))

sealed interface MoveEvent {
    data object Accepted : MoveEvent

    data object Downloaded : MoveEvent

    /** Android may clear the cache that it was downloaded to. */
    data object ApkGone : MoveEvent

    data object Installed : MoveEvent

    /** The user uninstalled the new app, and what it was given is gone with it. */
    data object AppGone : MoveEvent

    /** The new app restored the backup, all but [missing]. */
    data class Restored(val missing: Set<String>) : MoveEvent

    data object SetUp : MoveEvent

    data object RemovalStarted : MoveEvent

    data class Stopped(val problem: MoveProblem) : MoveEvent

    data object TriedAgain : MoveEvent
}

/** Null when [event] does not belong to this stage, such as a late answer to a step that is over. */
fun MoveStage.after(event: MoveEvent): MoveStage? =
    when (event) {
        MoveEvent.Accepted -> onlyIn(OFFERED, next = DOWNLOADING)
        MoveEvent.Downloaded -> onlyIn(DOWNLOADING, next = INSTALLING)
        MoveEvent.ApkGone -> onlyIn(INSTALLING, next = DOWNLOADING)
        MoveEvent.Installed -> onlyIn(INSTALLING, next = HANDING_OVER)
        MoveEvent.AppGone -> if (this is MoveStage.Doing && step >= HANDING_OVER) MoveStage.Doing(INSTALLING) else null
        is MoveEvent.Restored ->
            if (event.missing.isEmpty()) onlyIn(HANDING_OVER, next = SETTING_UP)
            else takeIf { it == MoveStage.Doing(HANDING_OVER) }?.failed(MoveProblem.Missing(event.missing))
        MoveEvent.SetUp -> onlyIn(SETTING_UP, next = CONFIRMED)
        MoveEvent.RemovalStarted -> onlyIn(CONFIRMED, next = REMOVING)
        is MoveEvent.Stopped ->
            takeIf { it is MoveStage.Doing && it.step in MoveStep.DOWNLOADING..MoveStep.SETTING_UP }
                ?.failed(event.problem)
        MoveEvent.TriedAgain -> if (this is MoveStage.Failed) MoveStage.Doing(step) else null
    }

private fun MoveStage.onlyIn(step: MoveStep, next: MoveStep): MoveStage? =
    if (this == MoveStage.Doing(step)) MoveStage.Doing(next) else null

private fun MoveStage.failed(problem: MoveProblem) = MoveStage.Failed(step, problem)

/** Whether leaving now leaves something half done, which Home then says. */
val Move.isUnderWay: Boolean
    get() = stage.step != OFFERED

/** A newer release takes the place of one that is not installed yet. */
fun moveFor(saved: Move?, offered: NewApp): Move =
    if (saved == null || (saved.app != offered && saved.stage.step <= INSTALLING)) Move(offered) else saved

/** Null for a release that is an ordinary update. */
fun UpdateHelper.Release.newApp(): NewApp? = move?.let {
    NewApp(it.packageName, it.version.toString(), it.apkName, it.sha256, url, sizeBytes)
}

/** What Android lets this app do, as far as Shizuku can let the new one do it too. */
internal data class OwnAccess(
    val permissions: List<String>,
    /** Named as `appops` does. */
    val ops: List<String>,
    val runsInBackground: Boolean,
    /** The setting with every accessibility service that is on. */
    val accessibilityServices: String,
)
