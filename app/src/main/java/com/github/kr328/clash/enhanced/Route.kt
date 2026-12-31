package com.github.kr328.clash.enhanced

import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import java.io.File
import java.security.MessageDigest

internal data class Node(
    val name: String, val type: String? = null, val address: String? = null,
    val dialer: String? = null, val relay: List<String> = emptyList(), val delay: Int = 0
)

internal data class Listener(val port: Int, val socks: Boolean)

internal fun listener(mixed: Int?, http: Int?, socks: Int?): Listener? {
    for (port in listOf(mixed, http)) {
        if (port != null && port in 1..65535) return Listener(port, false)
    }
    return socks?.takeIf { it in 1..65535 }?.let { Listener(it, true) }
}

// 拨号代理先建立连接，Relay 则严格遵循配置顺序。限制递归以防循环引用。
internal fun resolveChain(
    start: String, nodes: Map<String, Node>, selected: (String) -> String?
): List<Node> {
    val result = mutableListOf<Node>()
    val seen = mutableSetOf<String>()
    var count = 0
    fun visit(name: String) {
        require(++count <= 256 && seen.size < 64 && seen.add(name))
        val node = nodes[name] ?: Node(name)
        node.dialer?.let { visit(it) }
        if (node.relay.isNotEmpty()) {
            node.relay.forEach { visit(it) }
        } else {
            val next = selected(name)
            if (next.isNullOrBlank()) result.add(node) else visit(next)
        }
        seen.remove(name)
    }
    visit(start)
    return result
}

internal typealias Fields = Map<*, *>
internal fun Any?.strings(): List<String> = when (this) {
    is List<*> -> map { it.toString() }
    null -> emptyList()
    else -> listOf(toString())
}

internal data class ProfileInfo(val fields: Fields, val nodes: Map<String, Node>)

internal fun readProfile(dir: File): ProfileInfo {
    val options = LoaderOptions().apply {
        codePointLimit = 8 * 1024 * 1024
        maxAliasesForCollections = 50
        nestingDepthLimit = 60
    }
    val yaml = Yaml(SafeConstructor(options))
    fun read(file: File): Fields = file.bufferedReader().use { yaml.load<Any>(it) as Fields }
    val root = read(dir.resolve("config.yaml"))
    val nodes = mutableMapOf<String, Node>()
    fun collect(items: Any?) {
        (items as? List<*>)?.filterIsInstance<Fields>()?.forEach { item ->
            val name = item["name"] as? String ?: return@forEach
            val type = item["type"] as? String
            val host = item["server"]?.toString()
            val port = item["port"] ?: item["ports"]
            val address = host?.let {
                val label = if (':' in it) "[$it]" else it
                if (port == null) label else "$label:$port"
            }
            val relay = if (type.equals("relay", true)) item["proxies"].strings() else emptyList()
            nodes[name] = Node(name, type, address, item["dialer-proxy"] as? String, relay)
        }
    }
    // 只读取当前订阅声明的代理提供方，跳过已失效的缓存及二进制规则库。
    val providers = dir.resolve("providers").canonicalFile
    (root["proxy-providers"] as? Fields)?.values?.filterIsInstance<Fields>()?.forEach { provider ->
        collect(provider["payload"])
        val path = (provider["path"] as? String)?.takeIf { it.isNotBlank() } ?: run {
            val url = provider["url"] as? String ?: return@forEach
            // 与内核默认缓存文件名一致，摘要仅作文件索引。
            val key = MessageDigest.getInstance("MD5").digest(url.toByteArray())
                .joinToString("") { "%02x".format(it) }
            "proxies/$key"
        }
        val file = providers.resolve(path.trimStart('/')).canonicalFile
        if (file.path.startsWith(providers.path + File.separator) && file.isFile &&
            file.length() in 1..8388608) {
            runCatching { collect(read(file)["proxies"]) }
        }
    }
    collect(root["proxies"])
    collect(root["proxy-groups"])
    // 不在仪表盘缓存中保留节点密钥和完整规则。
    val keys = setOf("mixed-port", "port", "socks-port", "dns", "clash-for-android")
    return ProfileInfo(root.filterKeys { it in keys }, nodes)
}
