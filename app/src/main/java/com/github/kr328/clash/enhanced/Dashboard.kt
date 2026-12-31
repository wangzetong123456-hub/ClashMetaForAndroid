package com.github.kr328.clash.enhanced

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.view.View
import androidx.appcompat.app.AlertDialog
import com.github.kr328.clash.MainActivity
import com.github.kr328.clash.design.MainDesign
import com.github.kr328.clash.design.MainDesign.State
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.ui.ToastDuration
import com.github.kr328.clash.remote.StatusClient
import com.github.kr328.clash.util.withClash
import com.github.kr328.clash.util.withProfile
import kotlinx.coroutines.*
import java.util.Locale

// IPC 将上传和下载分别编码为 32 位，非字节单位保留两位小数。
internal fun bytes(encoded: Long): Long {
    val scale = ((encoded ushr 30) and 3).toInt()
    val value = encoded and 0x3fffffff
    return if (scale == 0) value else (value shl (scale * 10)) / 100
}

internal fun Context.exitText(exit: Exit): String {
    val missing = getString(R.string.en_missing)
    val country = exit.country?.let {
        if (it.length == 2) Locale("", it).getDisplayCountry(Locale.SIMPLIFIED_CHINESE) else it
    }
    return getString(R.string.en_exit, exit.ip, country ?: missing, exit.asn ?: missing, exit.org ?: missing)
}

internal fun Context.badge(p: Protection): String {
    fun mark(flag: Boolean) = getString(if (flag) R.string.en_yes else R.string.en_no)
    return if (p.tun) getString(R.string.en_badge, mark(p.hijack), mark(p.blockV6))
        else getString(R.string.en_no_tun)
}

internal class Dashboard(private val activity: MainActivity, private val design: MainDesign) {
    private val view = design.dashboard
    private val probe = Debouncer(activity)
    private var loading: Job? = null
    private var polling: Job? = null
    private var preferred: String? = null
    private var current: Route? = null
    private data class Totals(val time: Long, val upload: Long, val download: Long)
    private var last: Totals? = null
    private var testing = false
    private var failed = false
    private var connecting = false

    init {
        view.protect.setOnClickListener {
            activity.startActivity(Intent(activity, CheckActivity::class.java))
        }
        view.importClip.setOnClickListener { activity.importClipboard(design) }
        view.group.setOnClickListener {
            action {
                val names = withClash { queryProxyGroupNames(false) }
                AlertDialog.Builder(activity).setTitle(R.string.en_choose)
                    .setItems(names.toTypedArray()) { _, index ->
                        preferred = names[index]
                        refresh()
                    }.show()
            }
        }
        view.switchNode.setOnClickListener {
            val route = current ?: return@setOnClickListener
            val choices = route.choices ?: return@setOnClickListener
            if (choices.type != "Selector") {
                activity.launch { design.showToast(R.string.en_auto, ToastDuration.Long) }
                return@setOnClickListener
            }
            val options = choices.proxies.map { it.name }.toTypedArray()
            AlertDialog.Builder(activity).setTitle(R.string.en_switch)
                .setSingleChoiceItems(options, options.indexOf(choices.now)) { dialog, index ->
                    dialog.dismiss()
                    action {
                        withClash { check(patchSelector(checkNotNull(route.group), options[index])) }
                        if (polling?.isActive == true) refresh()
                    }
                }.show()
        }
        view.test.setOnClickListener {
            val group = current?.group ?: return@setOnClickListener
            action {
                testing = true
                view.test.isEnabled = false
                view.test.setText(R.string.en_testing)
                try {
                    withClash { healthCheck(group) }
                } finally {
                    testing = false
                    view.test.setText(R.string.en_test)
                    view.test.isEnabled = current?.group != null
                }
            }
        }
        view.refresh.setOnClickListener { refresh(manual = true) }
        updateTraffic(0, 0, 0)
    }

    private fun action(block: suspend () -> Unit) = activity.launch {
        try { block() } catch (e: CancellationException) { throw e }
        catch (_: Exception) { design.showToast(R.string.en_no_action, ToastDuration.Long) }
    }

    fun pause() {
        loading?.cancel()
        polling?.cancel()
        probe.cancel()
        last = null
    }

    fun starting() {
        failed = false
        connecting = true
        design.showState(State.Starting)
    }

    fun stop(error: Boolean) {
        connecting = false
        failed = error
        pause()
        current = null
        view.connected.visibility = View.GONE
        view.badge.setText(R.string.en_offline)
        view.graph.reset()
        updateTraffic(0, 0, 0)
        design.showState(if (error) State.Error else State.Off)
    }

    fun resume(running: Boolean, loaded: Boolean = false) {
        pause()
        loading = action {
            design.setProfileName(withProfile { queryActive()?.name })
            val ready = loaded || (running && withContext(Dispatchers.IO) {
                StatusClient(activity).currentProfile() != null
            })
            if (ready) {
                connecting = false
                failed = false
                design.showState(State.On)
                refresh()
            } else if (running || connecting) {
                starting()
            } else {
                stop(failed || activity.session.getBoolean("failed", false))
            }
        }
    }

    private fun refresh(manual: Boolean = false) {
        polling?.cancel()
        probe.cancel()
        current = null
        view.route.text = null
        view.group.isEnabled = false
        view.switchNode.isEnabled = false
        view.test.isEnabled = false
        view.connected.visibility = View.VISIBLE
        view.exitInfo.setText(R.string.en_probing)
        polling = activity.launch {
            launch {
                while (isActive) {
                    try {
                        sample(withClash { queryTrafficTotal() })
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        last = null
                        view.upload.setText(R.string.en_missing)
                        view.download.setText(R.string.en_missing)
                    }
                    delay(1000)
                }
            }
            try {
                design.setMode(withClash { queryTunnelState().mode })
                design.setHasProviders(withClash { queryProviders().isNotEmpty() })
                val info = activity.profileInfo()
                var key: Triple<String?, List<String>, Listener?>? = null
                while (isActive) {
                    val route = route(info, preferred)
                    current = route
                    val config = activity.effectiveConfig(info)
                    view.badge.text = activity.badge(config.protection)
                    view.network.setText(withContext(Dispatchers.IO) { activity.networkName() })
                    showRoute(route)
                    val next = Triple(route.group, route.nodes.map { it.name }, config.listener)
                    if (key != next) {
                        probe.cancel()
                        val port = config.listener
                        when {
                            route.direct -> view.exitInfo.setText(R.string.en_no_proxy)
                            port == null -> view.exitInfo.setText(R.string.en_no_port)
                            else -> {
                                view.exitInfo.setText(R.string.en_probing)
                                probe.submit(manual && key == null) {
                                    val exit = ExitProbe(port).query()
                                    view.exitInfo.text = exit?.let { activity.exitText(it) }
                                        ?: activity.getString(R.string.en_no_result)
                                }
                            }
                        }
                        key = next
                    }
                    delay(4000)
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                probe.cancel()
                view.exitInfo.setText(R.string.en_no_config)
                view.badge.setText(R.string.en_no_config)
            }
        }
    }

    private fun showRoute(route: Route) = with(activity) {
        val group = route.group
        view.group.text = group?.let { getString(R.string.en_group, it) } ?: getString(R.string.en_ungrouped)
        view.group.isEnabled = group != null
        view.switchNode.isEnabled = group != null
        view.test.isEnabled = group != null && !testing
        val unknown = getString(R.string.en_unknown)
        view.route.text = route.nodes.mapIndexed { i, node ->
            val title = when (i) {
                0 -> R.string.en_entry
                route.nodes.lastIndex -> R.string.en_last
                else -> R.string.en_hop
            }
            val delay = if (node.delay in 1..65534) getString(R.string.en_ms, node.delay)
                else getString(R.string.en_pending)
            getString(title, getString(R.string.en_node, node.name, node.type ?: unknown,
                node.address ?: unknown, delay))
        }.joinToString("\n↓\n").ifBlank { unknown }
    }

    private fun sample(value: Long) {
        val now = SystemClock.elapsedRealtime()
        val upload = bytes(value ushr 32)
        val download = bytes(value)
        val previous = last
        last = Totals(now, upload, download)
        val elapsed = (now - (previous?.time ?: now)).coerceAtLeast(1)
        val up = (upload - (previous?.upload ?: upload)).coerceAtLeast(0) * 1000 / elapsed
        val down = (download - (previous?.download ?: download)).coerceAtLeast(0) * 1000 / elapsed
        updateTraffic(up, down, upload + download)
        view.graph.record(up, down)
    }

    private fun updateTraffic(up: Long, down: Long, total: Long) = with(activity) {
        fun format(n: Long, speed: Boolean = false): String {
            val size = when {
                n < 1024 -> getString(R.string.en_bytes, n)
                n < 1048576 -> getString(R.string.en_kb, n / 1024.0)
                speed || n < 1073741824 -> getString(R.string.en_mb, n / 1048576.0)
                else -> getString(R.string.en_gb, n / 1073741824.0)
            }
            return if (speed) getString(R.string.en_per_second, size) else size
        }
        view.upload.text = getString(R.string.en_up, format(up, true))
        view.download.text = getString(R.string.en_down, format(down, true))
        view.total.text = getString(R.string.en_total, format(total))
    }
}
