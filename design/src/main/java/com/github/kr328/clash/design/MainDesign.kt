package com.github.kr328.clash.design

import android.content.Context
import android.view.View
import androidx.appcompat.app.AlertDialog
import com.github.kr328.clash.core.model.TunnelState
import android.view.HapticFeedbackConstants
import com.github.kr328.clash.design.databinding.DesignAboutBinding
import com.github.kr328.clash.design.databinding.DesignMainBinding
import com.github.kr328.clash.design.util.layoutInflater
import com.github.kr328.clash.design.util.resolveThemedColor
import com.github.kr328.clash.design.util.root
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class MainDesign(context: Context) : Design<MainDesign.Request>(context) {
    enum class Request {
        ToggleStatus,
        OpenProxy,
        OpenProfiles,
        OpenProviders,
        OpenLogs,
        OpenSettings,
        OpenHelp,
        OpenAbout,
    }

    private val binding = DesignMainBinding
        .inflate(context.layoutInflater, context.root, false)

    override val root: View
        get() = binding.root

    suspend fun setProfileName(name: String?) {
        withContext(Dispatchers.Main) {
            binding.profileName = name
        }
    }

    val dashboard get() = binding.dashboard

    enum class State(val title: Int, val detail: Int) {
        Off(R.string.en_off, R.string.en_start),
        Starting(R.string.en_starting, R.string.en_wait),
        On(R.string.en_on, R.string.en_stop),
        Error(R.string.en_error, R.string.en_retry)
    }

    fun showState(state: State) {
        binding.clashRunning = state == State.On
        binding.connection.apply {
            text = context.getString(state.title)
            subtext = context.getString(state.detail)
            isEnabled = state != State.Starting
            val attr = when (state) {
                State.On -> com.google.android.material.R.attr.colorPrimary
                State.Error -> com.google.android.material.R.attr.colorError
                State.Starting -> com.google.android.material.R.attr.colorSecondary
                State.Off -> R.attr.colorClashStopped
            }
            setCardBackgroundColor(this@MainDesign.context.resolveThemedColor(attr))
        }
    }

    suspend fun setMode(mode: TunnelState.Mode) {
        withContext(Dispatchers.Main) {
            binding.mode = when (mode) {
                TunnelState.Mode.Direct -> context.getString(R.string.en_direct)
                TunnelState.Mode.Global -> context.getString(R.string.en_global)
                TunnelState.Mode.Rule -> context.getString(R.string.en_rule)
                else -> context.getString(R.string.en_rule)
            }
        }
    }

    suspend fun setHasProviders(has: Boolean) {
        withContext(Dispatchers.Main) {
            binding.hasProviders = has
        }
    }

    suspend fun showAbout(versionName: String) {
        withContext(Dispatchers.Main) {
            val binding = DesignAboutBinding.inflate(context.layoutInflater).apply {
                this.versionName = versionName
            }

            AlertDialog.Builder(context)
                .setView(binding.root)
                .show()
        }
    }

    init {
        binding.self = this

        showState(State.Off)
    }

    fun request(request: Request) {
        if (request == Request.ToggleStatus)
            binding.connection.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        requests.trySend(request)
    }
}
