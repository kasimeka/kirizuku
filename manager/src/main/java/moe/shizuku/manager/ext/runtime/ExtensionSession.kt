package moe.shizuku.manager.ext.runtime

import java.util.concurrent.Executors
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel as cancelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.manager.ext.cap.CallContext
import moe.shizuku.manager.ext.cap.Capability
import moe.shizuku.manager.ext.cap.CapabilityRegistry
import moe.shizuku.manager.ext.cap.ExtensionGrant
import moe.shizuku.manager.ext.cap.ExtensionPermissions
import moe.shizuku.manager.ext.manifest.ExtensionId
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

sealed interface UiPickerRequest {
    data class OpenDocument(val mimeTypes: List<String>) : UiPickerRequest

    data class OpenMultipleDocuments(val mimeTypes: List<String>) : UiPickerRequest

    data class CreateDocument(val mimeType: String, val suggestedName: String) : UiPickerRequest
}

data class UiPermissionRequest(
    val extensionId: ExtensionId,
    val extensionName: String,
    val capability: Capability,
    val method: String,
)

sealed interface UiNavRequest {
    data class OpenAppDetail(val packageName: String, val userId: Int) : UiNavRequest

    data class OpenExtension(val extensionId: String) : UiNavRequest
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
    private val pickerHandler: (suspend (UiPickerRequest) -> List<String>)? = null,
    private val permissions: ExtensionPermissions? = null,
    private val permissionHandler: (suspend (UiPermissionRequest) -> ExtensionGrant)? = null,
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

    private val _pickerRequest = MutableStateFlow<UiPickerRequest?>(null)
    val pickerRequest: StateFlow<UiPickerRequest?> = _pickerRequest.asStateFlow()
    private var pendingPicker: CompletableDeferred<List<String>>? = null

    private val _permissionRequest = MutableStateFlow<UiPermissionRequest?>(null)
    val permissionRequest: StateFlow<UiPermissionRequest?> = _permissionRequest.asStateFlow()
    private var pendingPermission: CompletableDeferred<ExtensionGrant>? = null

    private val _navRequest = MutableStateFlow<UiNavRequest?>(null)
    val navRequest: StateFlow<UiNavRequest?> = _navRequest.asStateFlow()

    fun consumeNavRequest() {
        _navRequest.value = null
    }

    fun completePicker(uris: List<String>) {
        _pickerRequest.value = null
        val deferred = synchronized(this) { pendingPicker.also { pendingPicker = null } }
        deferred?.complete(uris)
    }

    fun completePermission(grant: ExtensionGrant) {
        _permissionRequest.value = null
        val deferred = synchronized(this) { pendingPermission.also { pendingPermission = null } }
        deferred?.complete(grant)
    }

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
        val provider = capabilities.providerFor(slice)
        val required = provider?.capability
        if (required != null && provider.requiresRuntimeGrant(method) && permissions != null) {
            if (!permissions.check(manifest.id, required)) {
                throw SecurityException("permission required for '${required.id}' — use kiri.await")
            }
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
                if (slice == "core" && isPickerMethod(method)) {
                    runCatching { awaitPicker(method, args) }
                } else if (slice == "core" && isNavMethod(method)) {
                    runCatching { dispatchNav(method, args) }
                } else {
                    runCatching {
                        ensureRuntimePermission(slice, method)
                        withContext(Dispatchers.IO) {
                            capabilities.invoke(callContext, slice, method, args)
                        }
                    }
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

    private fun isPickerMethod(method: String): Boolean =
        method == "pick_open_document" || method == "pick_open_multiple" || method == "pick_create_document"

    private fun isNavMethod(method: String): Boolean =
        method == "open_app_detail" || method == "open_extension"

    private fun dispatchNav(method: String, args: LuaValue): LuaValue {
        val m = args.asMapOrNull().orEmpty()
        when (method) {
            "open_app_detail" -> {
                val pkg = m["package_name"].asStrOrNull() ?: return LuaValue.Bool(false)
                val userId = m["user_id"].asIntOrNull() ?: 0
                _navRequest.value = UiNavRequest.OpenAppDetail(pkg, userId)
            }
            "open_extension" -> {
                val id = m["id"].asStrOrNull() ?: return LuaValue.Bool(false)
                _navRequest.value = UiNavRequest.OpenExtension(id)
            }
            else -> return LuaValue.Bool(false)
        }
        return LuaValue.Bool(true)
    }

    private suspend fun awaitPicker(method: String, args: LuaValue): LuaValue {
        val m = args.asMapOrNull().orEmpty()
        val req =
            when (method) {
                "pick_open_document" -> {
                    val mimes = m["mime_types"].asArrayOrNull()?.mapNotNull { it.asStrOrNull() }.orEmpty()
                    UiPickerRequest.OpenDocument(if (mimes.isEmpty()) listOf("*/*") else mimes)
                }
                "pick_open_multiple" -> {
                    val mimes = m["mime_types"].asArrayOrNull()?.mapNotNull { it.asStrOrNull() }.orEmpty()
                    UiPickerRequest.OpenMultipleDocuments(if (mimes.isEmpty()) listOf("*/*") else mimes)
                }
                else -> {
                    val mime = m["mime_type"].asStrOrNull()?.takeIf { it.isNotBlank() } ?: "application/octet-stream"
                    val name = m["suggested_name"].asStrOrNull().orEmpty()
                    UiPickerRequest.CreateDocument(mime, name)
                }
            }
        val uris =
            if (pickerHandler != null) {
                pickerHandler.invoke(req)
            } else {
                val deferred = CompletableDeferred<List<String>>()
                val previous =
                    synchronized(this) {
                        val old = pendingPicker
                        pendingPicker = deferred
                        old
                    }
                previous?.cancel()
                _pickerRequest.value = req
                deferred.await()
            }
        return when (req) {
            is UiPickerRequest.OpenMultipleDocuments -> LuaValue.Array(uris.map(LuaValue::Str))
            is UiPickerRequest.OpenDocument,
            is UiPickerRequest.CreateDocument -> uris.firstOrNull()?.let(LuaValue::Str) ?: LuaValue.Nil
        }
    }

    private suspend fun ensureRuntimePermission(slice: String, method: String) {
        if (permissions == null && permissionHandler == null) return
        val provider = capabilities.providerFor(slice) ?: return
        val required = provider.capability ?: return
        if (required !in manifest.capabilities) {
            throw SecurityException("extension '${manifest.id}' lacks capability '${required.id}'")
        }
        if (!provider.requiresRuntimeGrant(method)) return
        if (permissions?.check(manifest.id, required) == true) return
        val req = UiPermissionRequest(manifest.id, manifest.name, required, method)
        val grant =
            if (permissionHandler != null) {
                permissionHandler.invoke(req)
            } else {
                val deferred = CompletableDeferred<ExtensionGrant>()
                val previous =
                    synchronized(this) {
                        val old = pendingPermission
                        pendingPermission = deferred
                        old
                    }
                previous?.cancel()
                _permissionRequest.value = req
                deferred.await()
            }
        permissions?.record(manifest.id, required, grant)
        if (grant == ExtensionGrant.Denied) {
            throw SecurityException("permission denied: ${required.label}")
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        synchronized(this) {
            pendingPicker?.cancel()
            pendingPicker = null
            pendingPermission?.cancel()
            pendingPermission = null
        }
        _pickerRequest.value = null
        _permissionRequest.value = null
        _navRequest.value = null
        scope.cancelScope()
        vmExecutor.execute {
            val _ = runCatching { vm?.close() }
            vm = null
            vmExecutor.shutdown()
        }
    }
}
