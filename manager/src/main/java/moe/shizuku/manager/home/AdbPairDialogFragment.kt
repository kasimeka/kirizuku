package moe.shizuku.manager.home

import android.app.AlertDialog
import android.app.Application
import android.app.Dialog
import android.content.Context
import android.view.Gravity
import android.view.LayoutInflater
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import java.net.ConnectException
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import moe.shizuku.manager.R
import moe.shizuku.manager.adb.AdbInvalidPairingCodeException
import moe.shizuku.manager.adb.AdbKey
import moe.shizuku.manager.adb.AdbKeyException
import moe.shizuku.manager.adb.AdbMdns
import moe.shizuku.manager.adb.AdbPairingClient
import moe.shizuku.manager.adb.appAdbKey
import moe.shizuku.manager.adb.pairingOutcomeOf
import moe.shizuku.manager.databinding.AdbPairDialogBinding
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.Log
import moe.shizuku.manager.log.Pairing
import moe.shizuku.manager.utils.SettingsHelper

private val VALID_PORTS = 1..65535

fun showAdbPairDialog(activity: ComponentActivity, onDismiss: () -> Unit): Dialog {
    val viewModel = ViewModelProvider(activity)[ViewModel::class.java]
    val binding = AdbPairDialogBinding.inflate(LayoutInflater.from(activity))

    val dialog =
        AlertDialog.Builder(activity)
            .setTitle(R.string.dialog_adb_pairing_title)
            .setView(binding.root)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok, null)
            .create()
    dialog.setCanceledOnTouchOutside(false)
    dialog.setOnShowListener { onAdbPairDialogShow(activity, dialog, binding, viewModel) }
    dialog.setOnDismissListener { onDismiss() }
    viewModel.result.observe(activity) { error -> showPairingResult(activity, dialog, binding, error) }
    dialog.show()
    return dialog
}

private fun onAdbPairDialogShow(
    activity: ComponentActivity,
    dialog: AlertDialog,
    binding: AdbPairDialogBinding,
    viewModel: ViewModel,
) {
    binding.pairingCode.editText!!.doAfterTextChanged { binding.pairingCode.error = null }
    binding.pairingCode.error = null
    binding.developerOptions.setOnClickListener {
        SettingsHelper.launchOrHighlightWirelessDebugging(it.context)
    }

    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        val context = it.context
        val port = binding.port.editText!!.text.toString().toIntOrNull()
        if (port == null || port !in VALID_PORTS) {
            binding.port.error = context.getString(R.string.dialog_adb_invalid_port)
            return@setOnClickListener
        }
        viewModel.run(port, binding.pairingCode.editText!!.text.toString())
    }

    viewModel.port.observe(activity) { port ->
        val field = binding.port.editText!!
        if (port > 0 && field.text.isNullOrEmpty()) {
            field.setText(String.format(Locale.ROOT, "%d", port))
        }
    }
}

private fun showPairingResult(
    context: Context,
    dialog: AlertDialog,
    binding: AdbPairDialogBinding,
    error: Throwable?,
) {
    when (error) {
        null -> if (dialog.isShowing) dialog.dismiss()
        is ConnectException -> binding.port.error = context.getString(R.string.cannot_connect_port)
        is AdbInvalidPairingCodeException ->
            binding.pairingCode.error = context.getString(R.string.paring_code_is_wrong)
        is AdbKeyException ->
            Toast.makeText(context, context.getString(R.string.adb_error_key_store), Toast.LENGTH_LONG)
                .apply { setGravity(Gravity.CENTER, 0, 0) }
                .show()
    }
}

class ViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = getApplication<Application>().applicationContext

    private val _result = MutableLiveData<Throwable?>()
    val result = _result as LiveData<Throwable?>

    private val _port = MutableLiveData<Int>()
    val port = _port as LiveData<Int>

    @Volatile private var resolvedHost: String = "127.0.0.1"

    private val adbMdns: AdbMdns =
        AdbMdns(appContext, AdbMdns.TLS_PAIRING) {
            if (it.second > 0) resolvedHost = it.first
            _port.postValue(it.second)
        }

    init {
        adbMdns.start()
    }

    fun run(port: Int, password: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val record = Pairing(DIALOG)
            Log.work(record) {
                val host = resolvedHost
                val key = loadKey(record) ?: return@launch
                record.steps.add(KEY_LOADED)

                AdbPairingClient(host, port, password, key)
                    .use { it.runCatching { start() } }
                    .onFailure {
                        record.outcome = pairingOutcomeOf(it)
                        record.error = ErrorClass.of(it)
                        _result.postValue(it)
                    }
                    .onSuccess {
                        record.outcome = if (it) PAIRED else FAILED
                        if (it) {
                            record.steps.add(PAIRED)
                            _result.postValue(null)
                        }
                    }
            }
        }
    }

    // The keystore and its ciphers fail in ways of their own; every failure is the same answer to the user.
    private fun loadKey(record: Pairing): AdbKey? =
        try {
            appAdbKey(REPLACE)
        } catch (e: AdbKeyException) {
            record.outcome = KEY_STORE
            record.error = ErrorClass.of(e.cause ?: e)
            _result.postValue(e)
            null
        }

    override fun onCleared() {
        adbMdns.stop()
    }
}
