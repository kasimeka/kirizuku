package moe.shizuku.manager.utils

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.log.StateMachineEvent
import moe.shizuku.manager.log.StateMachineWhat

/** Background scope that logs uncaught exceptions instead of crashing the process. */
fun guardedScope(
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    onError: (Throwable) -> Unit = { error ->
        Log.event(StateMachineEvent(StateMachineWhat.BACKGROUND_TASK_FAILED, error = ErrorClass.of(error)))
    },
): CoroutineScope = CoroutineScope(SupervisorJob() + dispatcher + CoroutineExceptionHandler { _, e -> onError(e) })

/** For what a user started on a screen and expects to finish though the screen is left or drawn anew. */
val beyondScreens: CoroutineScope = guardedScope(Dispatchers.Main.immediate)
