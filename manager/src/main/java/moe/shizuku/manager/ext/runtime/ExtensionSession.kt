package moe.shizuku.manager.ext.runtime

import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.ext.cap.CallContext
import moe.shizuku.manager.ext.cap.CapabilityRegistry
import moe.shizuku.manager.ext.manifest.ExtensionManifest
import moe.shizuku.manager.ext.ui.UiNodeParser
import moe.shizuku.manager.ext.ui.UiScreenNode
import moe.shizuku.manager.ext.vm.LuaError
import moe.shizuku.manager.ext.vm.LuaResult
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ext.vm.LuaVm
import moe.shizuku.manager.ext.vm.VmLimits
import moe.shizuku.manager.ext.vm.asArrayOrNull
import moe.shizuku.manager.ext.vm.asIntOrNull
import moe.shizuku.manager.ext.vm.asMapOrNull
import moe.shizuku.manager.ext.vm.asStrOrNull
import moe.shizuku.manager.log.ExtensionEvent
import moe.shizuku.manager.log.ExtensionWhat
import moe.shizuku.manager.log.Log

sealed interface UiScreenState {
    data object Loading : UiScreenState

    data class Ready(val screen: UiScreenNode) : UiScreenState

    data class Failed(val message: String) : UiScreenState
}

/**
 * Owns one open extension screen's Lua VM on a dedicated single-thread dispatcher.
 * Coroutine jobs yielded by `kiri.await` execute on `Dispatchers.IO` and resume cleanly on the VM thread.
 */
class ExtensionSession(
    private val manifest: ExtensionManifest,
    private val preludeSource: String,
    private val entrySource: String,
    private val moduleLoader: (String) -> String?,
    private val capabilities: CapabilityRegistry,
    private val limits: VmLimits = VmLimits.SCREEN_UI,
) : AutoCloseable {
    private val vmExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "kiri-lua-${manifest.id.value}").apply { isDaemon = true }
    }
    private val vmDispatcher = vmExecutor.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + vmDispatcher)
    private val callContext = CallContext(extensionId = manifest.id, granted = manifest.capabilities)

    private var vm: LuaVm? = null
    private var closed = false

    private val _state = MutableStateFlow<UiScreenState>(UiScreenState.Loading)
    val state: StateFlow<UiScreenState> = _state.asStateFlow()

    fun start() {
        scope.launch {
            runCatching {
                val instance = LuaVm(limits)
                vm = instance
                when (val prelude = instance.loadChunk("_prelude.lua", preludeSource)) {
                    is LuaResult.Err -> {
                        fail(prelude.error)
                        return@launch
                    }
                    is LuaResult.Ok -> Unit
                }
                val wrapper = "function __kiri_boot()\n  kiri._register((function()\n$entrySource\nend)())\nend"
                when (val entry = instance.loadChunk(manifest.entry, wrapper)) {
                    is LuaResult.Err -> {
                        fail(entry.error)
                        return@launch
                    }
                    is LuaResult.Ok -> Unit
                }
                when (val booted = instance.call("__kiri_boot", hostCall = ::handleHostCall)) {
                    is LuaResult.Err -> {
                        fail(booted.error)
                        return@launch
                    }
                    is LuaResult.Ok -> Unit
                }
                val mounted = instance.call("kiri._mount", hostCall = ::handleHostCall)
                handleStepResult(mounted)
            }.onFailure { err ->
                Log.event(ExtensionEvent(ExtensionWhat.LOAD_FAILED, manifest.id.value))
                _state.value = UiScreenState.Failed(err.message ?: "failed to start extension")
            }
        }
    }

    fun dispatch(event: LuaValue) {
        if (closed) return
        scope.launch {
            val instance = vm ?: return@launch
            val result = instance.call("kiri._dispatch", event, ::handleHostCall)
            handleStepResult(result)
        }
    }

    fun dispatchClick(id: String) {
        dispatch(LuaValue.map("type" to LuaValue.of("click"), "id" to LuaValue.of(id)))
    }

    fun dispatchChange(id: String, value: LuaValue) {
        dispatch(LuaValue.map("type" to LuaValue.of("change"), "id" to LuaValue.of(id), "value" to value))
    }

    fun dispatchResume() {
        dispatch(LuaValue.map("type" to LuaValue.of("resume")))
    }

    private fun handleHostCall(slice: String, method: String, args: LuaValue): LuaValue {
        if (slice == "_require" && method == "load") {
            val name = args.asStrOrNull() ?: throw IllegalArgumentException("require expects a string")
            val source = moduleLoader(name) ?: throw IllegalArgumentException("module not found: $name")
            return LuaValue.Str(source)
        }
        return capabilities.invoke(callContext, slice, method, args)
    }

    private fun handleStepResult(result: LuaResult<LuaValue>) {
        when (result) {
            is LuaResult.Err -> fail(result.error)
            is LuaResult.Ok -> {
                val map = result.value.asMapOrNull().orEmpty()
                val viewValue = map["view"]
                if (viewValue != null && viewValue !is LuaValue.Nil) {
                    _state.value = UiScreenState.Ready(UiNodeParser.parseScreen(viewValue))
                }
                val jobs = map["jobs"].asArrayOrNull().orEmpty()
                jobs.forEach(::launchJob)
            }
        }
    }

    private fun launchJob(rawJob: LuaValue) {
        val jobMap = rawJob.asMapOrNull() ?: return
        val jobId = jobMap["id"].asIntOrNull() ?: return
        val slice = jobMap["slice"].asStrOrNull() ?: return
        val method = jobMap["method"].asStrOrNull() ?: return
        val args = jobMap["args"] ?: LuaValue.Nil
        scope.launch {
            val outcome =
                withContext(Dispatchers.IO) {
                    runCatching { capabilities.invoke(callContext, slice, method, args) }
                }
            if (closed) return@launch
            val instance = vm ?: return@launch
            val resumePayload =
                outcome.fold(
                    onSuccess = { value ->
                        LuaValue.map(
                            "id" to LuaValue.of(jobId),
                            "ok" to LuaValue.Bool(true),
                            "value" to value,
                        )
                    },
                    onFailure = { error ->
                        LuaValue.map(
                            "id" to LuaValue.of(jobId),
                            "ok" to LuaValue.Bool(false),
                            "value" to LuaValue.of(error.message ?: error.javaClass.simpleName),
                        )
                    },
                )
            handleStepResult(instance.call("kiri._resume", resumePayload, ::handleHostCall))
        }
    }

    private fun fail(error: LuaError) {
        val what =
            if (error is LuaError.BudgetExceeded) {
                ExtensionWhat.BUDGET_EXCEEDED
            } else {
                ExtensionWhat.RUNTIME_ERROR
            }
        Log.event(ExtensionEvent(what, manifest.id.value))
        _state.value = UiScreenState.Failed(error.message)
    }

    override fun close() {
        if (closed) return
        closed = true
        scope.cancel()
        vmExecutor.execute {
            val _ = runCatching { vm?.close() }
            vm = null
            vmExecutor.shutdown()
        }
    }
}
