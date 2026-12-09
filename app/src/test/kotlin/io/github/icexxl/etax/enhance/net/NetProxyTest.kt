package io.github.icexxl.etax.enhance.net

import io.github.mangi.eta.agent.terminal.linux.ProotCommandBuilder
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.Proxy
import java.net.URI

class NetProxyTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @After
    fun resetGlobalProxy() {
        NetProxyManager.updateConfig(NetProxyConfig())
    }

    @Test
    fun proxyAddressNormalizesValidatesAndFormatsUrls() {
        val http = ProxyAddress.parse(NetProxyType.HTTP, "http://127.0.0.1/", 7890)
        assertNotNull(http)
        assertEquals("http://127.0.0.1:7890", http!!.toSafeUriString())
        assertEquals("http://user%201:p%40ss@127.0.0.1:7890", http.toEnvUrl("user 1", "p@ss"))

        val ipv6 = ProxyAddress.parse(NetProxyType.SOCKS5, "fd00::1", 1080)
        assertNotNull(ipv6)
        assertEquals("socks5://[fd00::1]:1080", ipv6!!.toSafeUriString())
        assertEquals(Proxy.Type.SOCKS, ipv6.toJavaProxy().type())

        assertNull(ProxyAddress.parse(NetProxyType.HTTP, "bad host", 7890))
        assertNull(ProxyAddress.parse(NetProxyType.HTTP, "user@proxy", 7890))
        assertNull(ProxyAddress.parse(NetProxyType.HTTP, "127.0.0.1", 0))
        assertNull(ProxyAddress.parse(NetProxyType.HTTP, "", 7890))
    }

    @Test
    fun localHostsBypassesLoopbackLanAndCustomRules() {
        assertTrue(LocalHosts.isBypassed("localhost"))
        assertTrue(LocalHosts.isBypassed("127.0.0.1"))
        assertTrue(LocalHosts.isBypassed("::1"))
        assertTrue(LocalHosts.isBypassed("[::1]"))
        assertTrue(LocalHosts.isBypassed("10.1.2.3"))
        assertTrue(LocalHosts.isBypassed("172.16.5.4"))
        assertTrue(LocalHosts.isBypassed("192.168.100.1"))
        assertTrue(LocalHosts.isBypassed("nas.local"))
        assertFalse(LocalHosts.isBypassed("api.openai.com"))

        val custom = "*.corp.internal, .example.org, 100.64.0.0/10"
        assertTrue(LocalHosts.isBypassed("git.corp.internal", custom))
        assertTrue(LocalHosts.isBypassed("sub.example.org", custom))
        assertTrue(LocalHosts.isBypassed("100.100.1.2", custom))
        assertFalse(LocalHosts.isBypassed("100.128.0.1", custom))
        assertFalse(LocalHosts.isBypassed("openai.com", custom))

        val noProxy = LocalHosts.buildNoProxyEnv(custom)
        assertTrue(noProxy.contains("localhost"))
        assertTrue(noProxy.contains("*.corp.internal"))
        val webViewRules = LocalHosts.buildWebViewBypassRules(custom)
        assertTrue("[::1]" in webViewRules)
    }

    @Test
    fun netProxyStoreEncryptsConfigWithoutLeakingPlaintextCredentials() {
        val file = File(tempFolder.root, "etax_net_proxy.bin")
        val store = NetProxyStore { file }
        val secret = "SuperSecretP@ssw0rd"
        val original = NetProxyConfig(
            enabled = true,
            type = NetProxyType.HTTP,
            host = "192.168.1.50",
            port = 6152,
            username = "proxyUser",
            password = secret,
            bypassHosts = "*.corp.internal",
        )
        assertTrue(store.save(original))
        assertTrue(file.isFile)
        val raw = String(file.readBytes(), Charsets.ISO_8859_1)
        assertFalse(raw.contains(secret))
        assertFalse(raw.contains("proxyUser"))

        val loaded = store.load()
        assertEquals(original, loaded)
    }

    @Test
    fun netProxyManagerDrivesProxySelectorAndLinuxShellEnvVars() {
        assertEquals(emptyList<Pair<String, String>>(), NetProxyManager.envVarEntries())
        assertEquals(
            listOf(Proxy.NO_PROXY),
            NetProxyManager.proxySelector.select(URI("https://api.openai.com/v1/models")),
        )

        NetProxyManager.updateConfig(
            NetProxyConfig(
                enabled = true,
                type = NetProxyType.HTTP,
                host = "127.0.0.1",
                port = 6152,
                username = "u",
                password = "p",
                bypassHosts = "*.internal",
            ),
        )

        val publicSelected = NetProxyManager.proxySelector.select(URI("https://api.openai.com/v1/models"))
        assertEquals(1, publicSelected.size)
        assertEquals(Proxy.Type.HTTP, publicSelected.single().type())
        assertEquals(
            listOf(Proxy.NO_PROXY),
            NetProxyManager.proxySelector.select(URI("http://127.0.0.1:8080/health")),
        )
        assertEquals(
            listOf(Proxy.NO_PROXY),
            NetProxyManager.proxySelector.select(URI("http://svc.internal/api")),
        )

        val envMap = NetProxyManager.envVarEntries().toMap()
        assertEquals("http://u:p@127.0.0.1:6152", envMap["HTTP_PROXY"])
        assertEquals("http://u:p@127.0.0.1:6152", envMap["https_proxy"])
        assertTrue(envMap["NO_PROXY"].orEmpty().contains("*.internal"))

        val prefix = NetProxyManager.shellEnvPrefix()
        assertTrue(prefix.contains("HTTP_PROXY='http://u:p@127.0.0.1:6152'"))
        val prootPayload = ProotCommandBuilder.payload(
            rootfsPath = "/data/local/tmp/rootfs",
            command = "env",
            nativeDirectory = tempFolder.newFolder("native"),
            workspace = tempFolder.newFolder("workspace").absolutePath,
            tempDirectory = tempFolder.newFolder("tmp"),
            publicStorageGranted = false,
        )
        assertTrue(prootPayload.contains("HTTP_PROXY=http://u:p@127.0.0.1:6152"))
        assertTrue(prootPayload.contains("NO_PROXY="))
    }
}
