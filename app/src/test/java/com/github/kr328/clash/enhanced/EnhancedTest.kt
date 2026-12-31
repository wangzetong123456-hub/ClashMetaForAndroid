package com.github.kr328.clash.enhanced

import com.github.kr328.clash.core.model.ConfigurationOverride
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket

@OptIn(ExperimentalCoroutinesApi::class)
class EnhancedTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun fallbackKeepsOrderAndTimesOut() = runTest {
        val urls = mutableListOf<String>()
        val result = probeExit { url ->
            urls += url
            when (urls.size) {
                1 -> { delay(5100); error("timeout") }
                2 -> throw IOException()
                else -> """{"ip":"1.2.3.4","org":"AS42 Example","country":"JP"}"""
            }
        }
        assertEquals(5000L, currentTime)
        assertEquals(sources, urls)
        assertEquals(Exit("1.2.3.4", "JP", "AS42", "Example"), result)
    }

    @Test fun completeRecordStopsFallbackWithoutMixingIps() = runTest {
        var requests = 0
        val result = probeExit {
            if (++requests == 1) "ip=1.1.1.1\nloc=HK"
            else """{"ip":"2.2.2.2","country_code":"SG","asn":12,"isp":"Example"}"""
        }
        assertEquals(2, requests)
        assertEquals(Exit("2.2.2.2", "SG", "AS12", "Example"), result)
    }

    @Test fun partialTraceAndMalformedAnswers() = runTest {
        assertNull(probeExit { """{"ip":"localhost"}""" })
        assertEquals("HK", probeExit { if (it == sources.first()) "ip=1.1.1.1\nloc=HK" else "{" }?.country)
        assertNull(probeExit { throw IOException() })
    }

    @Test fun debounceOnlyRunsLastSelectionAfter800ms() = runTest {
        val subject = Debouncer(this)
        var count = 0
        subject.submit { count++ }
        advanceTimeBy(700)
        subject.submit { count++ }
        advanceTimeBy(799)
        runCurrent()
        assertEquals(0, count)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(1, count)
        subject.submit { count++ }
        subject.cancel()
        advanceUntilIdle()
        assertEquals(1, count)
        subject.submit(manual = true) { count++ }
        runCurrent()
        assertEquals(2, count)
    }

    @Test fun resolveDialerAndRelayWithSelector() {
        val dir = folder.newFolder()
        dir.resolve("config.yaml").writeText("""
            proxies:
              - {name: 入, type: ss, server: host.example, port: 443}
              - name: 出
                type: vmess
                dialer-proxy: 选择
            proxy-groups:
              - {name: 多跳, type: relay, proxies: [入, 中]}
        """.trimIndent())
        val nodes = readProfile(dir).nodes
        val chain = resolveChain("出", nodes) { if (it == "选择") "多跳" else null }
        assertEquals(listOf("入", "中", "出"), chain.map { it.name })
        assertEquals("host.example:443", chain.first().address)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectLoop() {
        resolveChain("a", mapOf("a" to Node("a", dialer = "b"))) { "a" }
    }

    @Test fun overridePriorityAndDisabledPorts() {
        val p = ConfigurationOverride(mixedPort = 999, socksPort = 666)
        val s = ConfigurationOverride(mixedPort = 0, httpPort = 0)
        val fields = mapOf("mixed-port" to 888, "port" to 123)
        assertEquals(Listener(666, true), effective(fields, p, s, true, true, true, false).listener)
        assertNull(listener(0, -1, 65536))
        assertEquals(Listener(123, false), listener(null, 123, 789))
    }

    @Test fun dnsAndOverrideRisk() {
        val p = ConfigurationOverride()
        val s = ConfigurationOverride()
        val dns = mapOf("enable" to true, "enhanced-mode" to "fake-ip",
            "nameserver" to listOf("https://example.com"), "default-nameserver" to listOf("tls://1.1.1.1"))
        fun protection() = effective(mapOf("dns" to dns), p, s, true, true, true, false).protection
        assertEquals(Verdict.PASS, protection().dnsVerdict)
        assertEquals(Verdict.RISK, protection().copy(tun = false).dnsVerdict)
        assertEquals(Verdict.RISK, protection().copy(hijack = false).dnsVerdict)
        assertEquals(Verdict.WARNING, protection().copy(fakeIp = false).dnsVerdict)
        p.dns.fallback = listOf("1.1.1.1")
        assertEquals(Verdict.RISK, protection().dnsVerdict)
        s.dns.fallback = listOf("tls://1.1.1.1")
        assertEquals(Verdict.PASS, protection().dnsVerdict)
        s.app.appendSystemDns = true
        assertEquals(Verdict.RISK, protection().dnsVerdict)
    }

    @Test fun ipv6UnknownMismatchAndBlocking() {
        val v4 = Exit("1.1.1.1", "HK", "AS1", null)
        val v6 = v4.copy(ip = "2400::1")
        val p = Protection(true, true, false, true, true, false)
        assertEquals(Verdict.WARNING, p.ipv6Verdict(v4, null))
        assertEquals(Verdict.RISK, p.ipv6Verdict(v4, v6.copy(asn = "AS2")))
        assertEquals(Verdict.PASS, p.ipv6Verdict(v4, v6))
        assertEquals(Verdict.PASS, p.copy(blockV6 = true).ipv6Verdict(v4, null))
        assertEquals(Verdict.WARNING, p.copy(bypass = true).ipv6Verdict(v4, v6))
        assertEquals(Verdict.RISK, p.copy(tun = false).ipv6Verdict(v4, null))
    }

    @Test fun proxyOnlyConnectsToLoopback() = runBlocking {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 5000
            val handshake = async(Dispatchers.IO) {
                server.accept().use {
                    it.soTimeout = 5000
                    it.getInputStream().bufferedReader().readLine()
                }
            }
            val probe = ExitProbe(Listener(server.localPort, false))
            assertNull(probe.query(listOf("https://probe.invalid/")))
            assertEquals("CONNECT probe.invalid:443 HTTP/1.1", handshake.await())
        }
    }

    @Test fun rejectLocalAddressesAndMissingBootstrap() {
        for (ip in listOf("127.0.0.1", "192.168.1.2", "fd00::1", "::1", "localhost"))
            assertNull(decodeExit("ip=$ip"))
        val p = ConfigurationOverride()
        p.dns.enable = true
        p.dns.nameServer = listOf("https://example.com")
        val config = effective(emptyMap<String, Any>(), p, ConfigurationOverride(), true, true, true, false)
        assertFalse(config.protection.encrypted)
    }

    @Test fun socksHandshakeStaysOnLoopback() = runBlocking {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 5000
            val handshake = async(Dispatchers.IO) {
                server.accept().use {
                    it.soTimeout = 5000
                    it.getInputStream().read()
                }
            }
            val probe = ExitProbe(Listener(server.localPort, true))
            assertNull(probe.query(listOf("https://probe.invalid/")))
            assertEquals(5, handshake.await())
        }
    }

    @Test fun onlyDeclaredProviderCanSupplyNodeMetadata() {
        val dir = folder.newFolder()
        dir.resolve("config.yaml").writeText("""
            proxy-providers:
              current: {type: file, path: ./current.yaml}
              unsafe: {type: file, path: ../other.yaml}
        """.trimIndent())
        val cache = dir.resolve("providers").apply { mkdirs() }
        cache.resolve("current.yaml").writeText("proxies: [{name: 本次, type: ss, port: 80, server: test}]")
        cache.resolve("old.yaml").writeText("proxies: [{name: 旧节点}]")
        dir.resolve("other.yaml").writeText("proxies: [{name: 不应读取}]")
        assertEquals(setOf("本次"), readProfile(dir).nodes.keys)
    }

    @Test fun packedTraffic() {
        assertEquals(520L, bytes(520))
        assertEquals(1536L, bytes((1L shl 30) or 150))
        assertEquals(1048576L, bytes((2L shl 30) or 100))
        assertEquals(1073741824L, bytes((3L shl 30) or 100))
    }
}
