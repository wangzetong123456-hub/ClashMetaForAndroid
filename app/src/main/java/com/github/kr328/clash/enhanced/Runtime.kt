package com.github.kr328.clash.enhanced

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.core.content.getSystemService
import com.github.kr328.clash.core.Clash
import com.github.kr328.clash.core.model.ProxyGroup
import com.github.kr328.clash.core.model.ProxySort
import com.github.kr328.clash.core.model.TunnelState
import com.github.kr328.clash.design.R
import com.github.kr328.clash.service.util.importedDir
import com.github.kr328.clash.util.withClash
import com.github.kr328.clash.util.withProfile
import java.net.Inet6Address

internal data class Route(
    val group: String?, val choices: ProxyGroup?, val nodes: List<Node>, val direct: Boolean
)

internal suspend fun route(info: ProfileInfo, preferred: String?): Route = withClash {
    val direct = queryTunnelState().mode == TunnelState.Mode.Direct
    val names = queryProxyGroupNames(false)
    val group = preferred?.takeIf { it in names } ?: names.firstOrNull()
    if (group == null) return@withClash Route(null, null, emptyList(), direct)
    val choices = queryProxyGroup(group, ProxySort.Default)
    val nodes = info.nodes.toMutableMap()
    fun remember(data: ProxyGroup) {
        for (live in data.proxies) {
            val node = nodes[live.name] ?: Node(live.name, live.type)
            nodes[live.name] = node.copy(delay = live.delay)
        }
    }
    remember(choices)
    val path = runCatching {
        resolveChain(group, nodes) { name ->
            if (name !in names) return@resolveChain null
            if (name == group) choices.now
            else queryProxyGroup(name, ProxySort.Default).also(::remember).now
        }
    }.getOrDefault(emptyList())
    Route(group, choices, path, direct || path.lastOrNull()?.name == "DIRECT")
}

internal suspend fun Context.profileInfo(): ProfileInfo = withProfile {
    val active = checkNotNull(queryActive())
    readProfile(importedDir.resolve(active.uuid.toString()))
}

@Suppress("DEPRECATION")
internal fun Context.networkName(): Int {
    val manager = getSystemService<ConnectivityManager>() ?: return R.string.en_unknown
    val transports = manager.allNetworks.mapNotNull { manager.getNetworkCapabilities(it) }
        .filter { it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            !it.hasTransport(NetworkCapabilities.TRANSPORT_VPN) }
    return when {
        transports.any { it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) } -> R.string.en_wifi
        transports.any { it.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) } -> R.string.en_cell
        else -> R.string.en_other
    }
}

@Suppress("DEPRECATION")
internal suspend fun Context.effectiveConfig(info: ProfileInfo): Effective = withClash {
    val manager = checkNotNull(getSystemService<ConnectivityManager>())
    // 根据本应用隧道的实际地址核对 IPv6，避免把尚未重连的设置显示成已生效。
    val addresses = manager.allNetworks.mapNotNull { manager.getLinkProperties(it)?.linkAddresses }
        .firstOrNull { list -> list.any { it.address.hostAddress == "172.19.0.1" } }
    val prefs = session
    effective(info.fields, queryOverride(Clash.OverrideSlot.Persist),
        queryOverride(Clash.OverrideSlot.Session), addresses != null,
        prefs.getBoolean("hijack", false), addresses?.none { it.address is Inet6Address } == true,
        prefs.getBoolean("bypass", true))
}
