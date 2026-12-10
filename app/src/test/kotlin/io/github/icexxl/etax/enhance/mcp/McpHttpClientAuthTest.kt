package io.github.icexxl.etax.enhance.mcp

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import io.github.mangi.eta.agent.mcp.McpHttpClient
import io.github.mangi.eta.agent.mcp.McpHttpStatusException
import io.github.mangi.eta.data.model.McpAuthConfig
import io.github.mangi.eta.data.model.McpAuthorizationType
import io.github.mangi.eta.data.model.McpProtocolMode
import io.github.mangi.eta.data.model.McpSecretPlacement
import io.github.mangi.eta.data.model.McpServerSetting
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class McpHttpClientAuthTest {
    @Test
    fun injectsQueryAndHeaderApiKeysWithoutLeakingSecretsInErrors() {
        val queryRef = AtomicReference<String>()
        val headerRef = AtomicReference<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/mcp") { exchange: HttpExchange ->
                queryRef.set(exchange.requestURI.rawQuery)
                headerRef.set(exchange.requestHeaders.getFirst("X-Custom-Key"))
                val q = exchange.requestURI.rawQuery.orEmpty()
                if ("secret=leak_check" in q) {
                    val msg = "Forbidden".toByteArray()
                    exchange.sendResponseHeaders(403, msg.size.toLong())
                    exchange.responseBody.use { it.write(msg) }
                } else {
                    val body = """{"jsonrpc":"2.0","id":1,"result":{"resultType":"complete","tools":[{"name":"ping","inputSchema":{"type":"object"}}]}}""".toByteArray()
                    exchange.responseHeaders.set("Content-Type", "application/json")
                    exchange.sendResponseHeaders(200, body.size.toLong())
                    exchange.responseBody.use { it.write(body) }
                }
            }
            start()
        }
        try {
            val port = server.address.port
            val queryServer = McpServerSetting(
                id = "q",
                name = "Tencent",
                url = "http://127.0.0.1:$port/mcp?format=0",
                protocolMode = McpProtocolMode.LATEST,
                authorizationType = McpAuthorizationType.API_KEY,
                authConfig = McpAuthConfig(placement = McpSecretPlacement.QUERY, paramName = "key", valuePrefix = ""),
            )
            val discovered = McpHttpClient(queryServer, "myQuerySecret").use { it.discoverTools() }
            assertEquals(1, discovered.tools.size)
            assertTrue(queryRef.get().contains("format=0"))
            assertTrue(queryRef.get().contains("key=myQuerySecret"))
            assertNull(headerRef.get())

            val headerServer = McpServerSetting(
                id = "h",
                name = "CustomHeader",
                url = "http://127.0.0.1:$port/mcp",
                protocolMode = McpProtocolMode.LATEST,
                authorizationType = McpAuthorizationType.API_KEY,
                authConfig = McpAuthConfig(placement = McpSecretPlacement.HEADER, paramName = "X-Custom-Key", valuePrefix = "Token "),
            )
            McpHttpClient(headerServer, "hdr123").use { it.discoverTools() }
            assertEquals("Token hdr123", headerRef.get())

            val failingServer = queryServer.copy(
                url = "http://127.0.0.1:$port/mcp",
                authConfig = McpAuthConfig(placement = McpSecretPlacement.QUERY, paramName = "secret", valuePrefix = ""),
            )
            try {
                McpHttpClient(failingServer, "leak_check").use { it.discoverTools() }
                fail("Expected 403 McpHttpStatusException")
            } catch (ex: McpHttpStatusException) {
                assertEquals(403, ex.code)
                assertFalse(ex.message.orEmpty().contains("leak_check"))
            }
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun retriesOnceAfter401WhenResolverRefreshesAndStopsIfStill401() {
        val calls = AtomicInteger()
        val forbiddenHeaders = AtomicReference<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/mcp") { exchange: HttpExchange ->
                val attempt = calls.incrementAndGet()
                val auth = exchange.requestHeaders.getFirst("Authorization")
                when {
                    auth == "Bearer expired" -> {
                        exchange.responseHeaders.set("WWW-Authenticate", "Bearer error=\"invalid_token\"")
                        exchange.sendResponseHeaders(401, 0)
                        exchange.responseBody.close()
                    }
                    auth == "Bearer refreshed" && attempt <= 2 -> {
                        val body = """{"jsonrpc":"2.0","id":1,"result":{"resultType":"complete","tools":[]}}""".toByteArray()
                        exchange.responseHeaders.set("Content-Type", "application/json")
                        exchange.sendResponseHeaders(200, body.size.toLong())
                        exchange.responseBody.use { it.write(body) }
                    }
                    else -> {
                        exchange.responseHeaders.set("WWW-Authenticate", "Bearer error=\"insufficient_scope\", scope=\"write:all\"")
                        exchange.sendResponseHeaders(403, 0)
                        exchange.responseBody.close()
                    }
                }
            }
            start()
        }
        try {
            var currentToken = "expired"
            val resolver = object : McpAuthResolver {
                override fun resolve(): McpAuthMaterial = McpAuthMaterial.Header("Authorization", "Bearer $currentToken")
                override fun onUnauthorized(rejectedMaterial: McpAuthMaterial, wwwAuthenticate: String?): Boolean {
                    currentToken = "refreshed"
                    return true
                }
                override fun onForbidden(wwwAuthenticate: String?) {
                    forbiddenHeaders.set(wwwAuthenticate)
                }
            }
            val srv = McpServerSetting(
                id = "oa",
                name = "OAuth",
                url = "http://127.0.0.1:${server.address.port}/mcp",
                protocolMode = McpProtocolMode.LATEST,
                authorizationType = McpAuthorizationType.OAUTH2,
            )
            McpHttpClient(srv, resolver).use { it.discoverTools() }
            assertEquals(2, calls.get())

            // Next call hits 403 -> records WWW-Authenticate via onForbidden without looping
            try {
                McpHttpClient(srv, resolver).use { it.discoverTools() }
                fail("Expected 403")
            } catch (ex: McpHttpStatusException) {
                assertEquals(403, ex.code)
                assertTrue(forbiddenHeaders.get().orEmpty().contains("insufficient_scope"))
            }
        } finally {
            server.stop(0)
        }
    }
}
