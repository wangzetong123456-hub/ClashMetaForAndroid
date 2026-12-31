package com.github.kr328.clash.enhanced

import com.github.kr328.clash.core.model.ConfigurationOverride

internal enum class Verdict { PASS, WARNING, RISK }

internal data class Protection(
    val tun: Boolean, val hijack: Boolean, val blockV6: Boolean,
    val encrypted: Boolean, val fakeIp: Boolean, val bypass: Boolean
) {
    val dnsVerdict get() = when {
        !tun || !hijack || !encrypted -> Verdict.RISK
        !fakeIp || bypass -> Verdict.WARNING
        else -> Verdict.PASS
    }

    fun ipv6Verdict(v4: Exit?, v6: Exit?) = when {
        !tun -> Verdict.RISK
        blockV6 -> if (bypass) Verdict.WARNING else Verdict.PASS
        v4?.verified != true || v6?.verified != true -> Verdict.WARNING
        v4.asn != v6.asn || v4.country != v6.country -> Verdict.RISK
        bypass -> Verdict.WARNING
        else -> Verdict.PASS
    }
}

internal data class Effective(val listener: Listener?, val protection: Protection)

// 和内核加载顺序一致。显式的 0 表示禁用端口，不能回退到订阅里的旧端口。
internal fun effective(
    fields: Fields, persist: ConfigurationOverride, session: ConfigurationOverride,
    tun: Boolean, hijack: Boolean, blockV6: Boolean, bypass: Boolean
): Effective {
    fun number(key: String) = fields[key]?.toString()?.toIntOrNull()
    val port = listener(
        session.mixedPort ?: persist.mixedPort ?: number("mixed-port"),
        session.httpPort ?: persist.httpPort ?: number("port"),
        session.socksPort ?: persist.socksPort ?: number("socks-port")
    )
    val dns = fields["dns"] as? Fields
    val app = fields["clash-for-android"] as? Fields
    val s = session.dns
    val p = persist.dns
    val enabled = s.enable ?: p.enable ?: (dns?.get("enable") == true)
    // DNS 未开启时，内核会补入系统解析器，此时不能判定为全程加密。
    val system = session.app.appendSystemDns ?: persist.app.appendSystemDns ?:
        (app?.get("append-system-dns") == true)
    val mode = s.enhancedMode ?: p.enhancedMode
    val fake = if (mode != null) mode == ConfigurationOverride.DnsEnhancedMode.FakeIp
        else dns?.get("enhanced-mode") == "fake-ip"
    val primary = s.nameServer ?: p.nameServer ?: dns?.get("nameserver").strings()
    // 省略引导解析时，mihomo 内置的是明文 DNS，不能按加密处理。
    val bootstrap = s.defaultServer ?: p.defaultServer ?: dns?.get("default-nameserver").strings()
    val servers = primary + (s.fallback ?: p.fallback ?: dns?.get("fallback").strings()) +
        bootstrap +
        listOf("proxy-server-nameserver", "direct-nameserver").flatMap { dns?.get(it).strings() } +
        listOf(dns?.get("nameserver-policy"), dns?.get("proxy-server-nameserver-policy"),
            p.nameserverPolicy, s.nameserverPolicy).flatMap { map ->
            (map as? Fields)?.values.orEmpty().flatMap { it.strings() }
        }
    val encrypted = enabled && !system && primary.isNotEmpty() && bootstrap.isNotEmpty() && servers.all {
        it.startsWith("https://") || it.startsWith("tls://")
    }
    return Effective(port, Protection(tun, hijack, blockV6, encrypted, fake, bypass))
}
