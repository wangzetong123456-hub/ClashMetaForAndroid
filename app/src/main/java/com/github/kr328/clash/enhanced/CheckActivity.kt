package com.github.kr328.clash.enhanced

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import com.github.kr328.clash.BaseActivity
import com.github.kr328.clash.OverrideSettingsActivity
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.enhanced.CheckDesign
import com.github.kr328.clash.design.ui.ToastDuration
import com.github.kr328.clash.service.store.ServiceStore
import kotlinx.coroutines.*

class CheckActivity : BaseActivity<CheckDesign>() {
    private var report: Job? = null
    private val view get() = checkNotNull(design).binding

    override suspend fun main() {
        setContentDesign(CheckDesign(this))
        val store = ServiceStore(this)
        view.back.setOnClickListener { finish() }
        view.dns.isChecked = store.dnsHijacking
        view.ipv6.isChecked = !store.allowIpv6
        view.bypass.isChecked = !store.allowBypass
        view.dns.setOnCheckedChangeListener { _, checked -> store.dnsHijacking = checked }
        view.ipv6.setOnCheckedChangeListener { _, checked -> store.allowIpv6 = !checked }
        view.bypass.setOnCheckedChangeListener { _, checked -> store.allowBypass = !checked }
        view.overrideSettings.setOnClickListener {
            startActivity(Intent(this, OverrideSettingsActivity::class.java))
        }
        view.vpn.setOnClickListener { open(Intent(Settings.ACTION_VPN_SETTINGS)) }
        view.ipLeak.setOnClickListener { open(Intent(Intent.ACTION_VIEW, Uri.parse("https://ipleak.net/"))) }
        view.browserDns.setOnClickListener {
            open(Intent(Intent.ACTION_VIEW, Uri.parse("https://browserleaks.com/dns")))
        }
        view.check.setOnClickListener { inspect(true) }
        for (event in events) {
            when (event) {
                Event.ActivityStop -> report?.cancel()
                Event.ActivityStart, Event.ClashStop, Event.ProfileLoaded, Event.ServiceRecreated ->
                    if (activityStarted) inspect(false)
                else -> Unit
            }
        }
    }

    override fun onStopped(cause: String?) {
        events.trySend(Event.ClashStop)
    }

    private fun open(intent: Intent) {
        try { startActivity(intent) } catch (_: Exception) {
            launch { design?.showToast(R.string.en_unavailable, ToastDuration.Long) }
        }
    }

    private fun label(verdict: Verdict) = getString(when (verdict) {
        Verdict.PASS -> R.string.en_pass
        Verdict.WARNING -> R.string.en_warn
        Verdict.RISK -> R.string.en_risk
    })

    private fun dnsText(p: Protection): String {
        val reasons = buildList {
            if (!p.tun) add(R.string.en_no_tun)
            if (!p.hijack) add(R.string.en_no_hijack)
            if (!p.encrypted) add(R.string.en_unsafe)
            else if (!p.fakeIp) add(R.string.en_fake)
            if (p.bypass) add(R.string.en_excluded)
            if (isEmpty()) add(R.string.en_safe)
        }
        return getString(R.string.en_dns_result, label(p.dnsVerdict), reasons.joinToString("\n") { getString(it) })
    }

    private fun unavailable(reason: Int) {
        view.v4Report.text = getString(R.string.en_v4_result, label(Verdict.WARNING), getString(reason))
        view.v6Report.text = getString(R.string.en_v6_result, label(Verdict.WARNING), getString(reason))
    }

    private fun inspect(runProbe: Boolean) {
        report?.cancel()
        report = launch {
            view.check.isEnabled = !runProbe
            view.v4Report.text = null
            view.v6Report.text = null
            view.dnsReport.text = null
            try {
                if (!clashRunning) {
                    view.status.setText(R.string.en_offline)
                    if (runProbe) {
                        unavailable(R.string.en_offline)
                        view.dnsReport.text = getString(R.string.en_dns_result,
                            label(Verdict.RISK), getString(R.string.en_no_tun))
                    }
                    return@launch
                }
                val info = profileInfo()
                val config = effectiveConfig(info)
                val p = config.protection
                view.status.text = badge(p)
                view.dnsReport.text = dnsText(p)
                if (!runProbe) return@launch
                if (route(info, null).direct) return@launch unavailable(R.string.en_no_proxy)
                val port = config.listener ?: return@launch unavailable(R.string.en_no_port)
                view.v4Report.setText(R.string.en_probing)
                val probe = ExitProbe(port)
                val result = probe.query()
                // 分别请求单栈域名。代理出口可访问 IPv6 并不能证明设备绕过了隧道。
                val v4 = result?.takeUnless { it.v6 } ?:
                    probe.query(listOf("https://api-ipv4.ip.sb/geoip"))?.takeUnless { it.v6 }
                view.v4Report.text = getString(R.string.en_v4_result,
                    label(if (v4?.verified == true) Verdict.PASS else Verdict.WARNING),
                    v4?.let { exitText(it) } ?: getString(R.string.en_no_result))
                view.v6Report.setText(R.string.en_probing)
                val v6 = result?.takeIf { it.v6 } ?:
                    probe.query(listOf("https://api-ipv6.ip.sb/geoip"))?.takeIf { it.v6 }
                val reason = when {
                    !p.tun -> R.string.en_no_tun
                    p.blockV6 -> R.string.en_blocked
                    v4?.verified != true || v6?.verified != true -> R.string.en_uncertain
                    v4.asn != v6.asn || v4.country != v6.country -> R.string.en_different
                    else -> R.string.en_same
                }
                val details = listOfNotNull(getString(reason), v6?.let { exitText(it) },
                    getString(R.string.en_excluded).takeIf { p.bypass }).joinToString("\n")
                view.v6Report.text = getString(R.string.en_v6_result, label(p.ipv6Verdict(v4, v6)), details)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                view.status.setText(R.string.en_no_config)
                if (runProbe) {
                    unavailable(R.string.en_no_config)
                    view.dnsReport.text = getString(R.string.en_dns_result,
                        label(Verdict.WARNING), getString(R.string.en_no_config))
                }
            } finally {
                view.check.isEnabled = true
            }
        }
    }
}
