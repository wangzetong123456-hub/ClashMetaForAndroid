package com.github.kr328.clash.enhanced

import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit

internal data class Exit(val ip: String, val country: String?, val asn: String?, val org: String?) {
    val v6 get() = ':' in ip
    val verified get() = country != null && asn != null
}

internal val sources = listOf(
    "https://www.cloudflare.com/cdn-cgi/trace",
    "https://api.ip.sb/geoip",
    "https://ipinfo.io/json"
)

internal fun decodeExit(body: String): Exit? {
    val fields = if (body.trimStart().startsWith("{")) {
        Json.parseToJsonElement(body).jsonObject.mapValues {
            (it.value as? JsonPrimitive)?.contentOrNull.orEmpty()
        }
    } else {
        body.lineSequence().associate { it.substringBefore('=') to it.substringAfter('=', "").trim() }
    }
    fun field(key: String) = fields[key]?.takeIf { it.isNotBlank() }
    val ip = field("ip") ?: return null
    // 只验证地址字面量，绝不通过系统解析器查询接口返回的内容。
    if (':' in ip) {
        if (!ip.matches(Regex("[0-9a-fA-F:]{2,39}"))) return null
    } else {
        val parts = ip.split('.')
        if (parts.size != 4 || parts.any { it.length !in 1..3 || it.any { char -> char !in '0'..'9' } ||
                it.toIntOrNull() !in 0..255 }) return null
    }
    val address = java.net.InetAddress.getByName(ip)
    if (':' in ip && (address !is java.net.Inet6Address || (address.address[0].toInt() and 0xfe) == 0xfc)) return null
    if (address.isLoopbackAddress || address.isAnyLocalAddress || address.isLinkLocalAddress ||
        address.isSiteLocalAddress || address.isMulticastAddress) return null
    val org = field("org") ?: field("asn_organization") ?: field("isp") ?: field("organization")
    val asn = (field("asn") ?: org?.substringBefore(' ')?.takeIf { it.startsWith("AS") })
        ?.removePrefix("AS")?.toLongOrNull()?.let { "AS$it" }
    return Exit(ip, field("country_code") ?: field("country") ?: field("loc"),
        asn, org?.removePrefix("$asn "))
}

internal suspend fun probeExit(
    urls: List<String> = sources, request: suspend (String) -> String
): Exit? {
    var partial: Exit? = null
    for (url in urls) {
        currentCoroutineContext().ensureActive()
        val result = try {
            withTimeoutOrNull(5000) { decodeExit(request(url)) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) { null } ?: continue
        // trace 没有 ASN，继续查询完整记录，禁止把不同地址的字段拼在一起。
        if (result.verified) return result
        if (partial == null || result.country != null) partial = result
    }
    return partial
}

internal class ExitProbe(port: Listener) {
    // 显式指定唯一代理，禁用重定向和重试。每次刷新新建连接，避免复用旧节点隧道。
    private val client by lazy {
        val type = if (port.socks) Proxy.Type.SOCKS else Proxy.Type.HTTP
        OkHttpClient.Builder()
            .proxy(Proxy(type, InetSocketAddress("127.0.0.1", port.port)))
            .callTimeout(5, TimeUnit.SECONDS)
            .followRedirects(false)
            .retryOnConnectionFailure(false)
            .build()
    }

    private suspend fun request(url: String): String = withContext(Dispatchers.IO) {
        val call = client.newCall(Request.Builder().url(url).header("Connection", "close").build())
        val cancel = launch(start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally { call.cancel() }
        }
        try {
            call.execute().use { response ->
                check(response.isSuccessful)
                response.peekBody(32768).string()
            }
        } finally {
            cancel.cancel()
        }
    }

    suspend fun query(urls: List<String> = sources) = withContext(Dispatchers.IO) {
        probeExit(urls, ::request)
    }
}

internal class Debouncer(private val scope: CoroutineScope) {
    private var pending: Job? = null
    fun cancel() = pending?.cancel()
    fun submit(manual: Boolean = false, run: suspend () -> Unit) {
        cancel()
        pending = scope.launch {
            if (!manual) delay(800)
            run()
        }
    }
}
