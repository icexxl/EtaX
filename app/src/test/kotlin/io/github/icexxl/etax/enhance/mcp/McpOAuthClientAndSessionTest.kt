package io.github.icexxl.etax.enhance.mcp

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import io.github.icexxl.etax.enhance.mcp.oauth.McpOAuthClient
import io.github.icexxl.etax.enhance.mcp.oauth.McpOAuthException
import io.github.icexxl.etax.enhance.mcp.oauth.McpOAuthSessionManager
import io.github.icexxl.etax.enhance.mcp.oauth.McpOAuthState
import io.github.icexxl.etax.enhance.mcp.oauth.McpOAuthStateStorage
import io.github.mangi.eta.data.model.McpAuthConfig
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class McpOAuthClientAndSessionTest {
    private class InMemoryStorage : McpOAuthStateStorage {
        private val map = ConcurrentHashMap<String, McpOAuthState>()
        override fun read(serverId: String): McpOAuthState? = map[serverId]
        override fun write(serverId: String, state: McpOAuthState) {
            map[serverId] = state
        }
        override fun delete(serverId: String) {
            map.remove(serverId)
        }
    }

    @Test
    fun discoversMetadataRegistersClientAndExchangesPkceCode() {
        val tokenCalls = AtomicInteger()
        var dcrReject = false
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            val baseProvider: () -> String = { "http://127.0.0.1:${address.port}" }
            createContext("/mcp") { ex: HttpExchange ->
                ex.responseHeaders.set(
                    "WWW-Authenticate",
                    "Bearer resource_metadata=\"${baseProvider()}/.well-known/oauth-protected-resource/mcp\", scope=\"mcp:read\"",
                )
                ex.sendResponseHeaders(401, 0)
                ex.responseBody.close()
            }
            createContext("/.well-known/oauth-protected-resource/mcp") { ex: HttpExchange ->
                val json = """{"resource":"${baseProvider()}/mcp","authorization_servers":["${baseProvider()}"],"scopes_supported":["mcp:read"]}"""
                respondJson(ex, 200, json)
            }
            createContext("/.well-known/oauth-authorization-server") { ex: HttpExchange ->
                val base = baseProvider()
                val json = """{"issuer":"$base","authorization_endpoint":"$base/authorize","token_endpoint":"$base/token","registration_endpoint":"$base/register","code_challenge_methods_supported":["S256"]}"""
                respondJson(ex, 200, json)
            }
            createContext("/register") { ex: HttpExchange ->
                if (dcrReject) {
                    respondJson(ex, 403, """{"error":"access_denied"}""")
                } else {
                    respondJson(ex, 201, """{"client_id":"dcr-client-1"}""")
                }
            }
            createContext("/token") { ex: HttpExchange ->
                tokenCalls.incrementAndGet()
                val body = ex.requestBody.bufferedReader().readText()
                assertTrue(body.contains("code_verifier="))
                assertTrue(body.contains("client_id=dcr-client-1"))
                respondJson(ex, 200, """{"access_token":"tok-1","refresh_token":"ref-1","expires_in":3600}""")
            }
            start()
        }
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val client = McpOAuthClient(OkHttpClient(), allowInsecureLoopback = true)
            val setup = client.prepareAuthorization(
                serverUrl = "$base/mcp",
                authConfig = McpAuthConfig(),
                redirectUri = "http://127.0.0.1:43210/oauth/callback",
            )
            assertEquals("dcr-client-1", setup.clientId)
            assertTrue(setup.authorizationUrl.contains("code_challenge_method=S256"))
            assertTrue(setup.authorizationUrl.contains("resource="))
            assertTrue(setup.authorizationUrl.contains("scope=mcp%3Aread"))

            val code = client.parseCallbackUrl(
                rawUrl = "http://127.0.0.1:43210/oauth/callback?code=abc123&state=${setup.state}&iss=${java.net.URLEncoder.encode(base, "UTF-8")}",
                expectedRedirectUri = setup.redirectUri,
                expectedState = setup.state,
                expectedIssuer = base,
            )
            assertEquals("abc123", code)

            try {
                client.parseCallbackUrl(
                    rawUrl = "http://127.0.0.1:43210/oauth/callback?code=abc123&state=${setup.state}&iss=https://evil.invalid",
                    expectedRedirectUri = setup.redirectUri,
                    expectedState = setup.state,
                    expectedIssuer = base,
                )
                fail("Expected issuer mismatch rejection")
            } catch (_: McpOAuthException) {
            }

            val tokenState = client.exchangeAuthorizationCode(setup, code, nowMs = 1_000L)
            assertEquals("tok-1", tokenState.accessToken)
            assertEquals("ref-1", tokenState.refreshToken)
            assertEquals(1, tokenCalls.get())

            // DCR 403 surfaces clear Chinese fallback guidance
            dcrReject = true
            try {
                client.prepareAuthorization("$base/mcp", McpAuthConfig(), "http://127.0.0.1:43210/oauth/callback")
                fail("Expected dcr_rejected")
            } catch (ex: McpOAuthException) {
                assertTrue(ex.requiresDcrFallback)
                assertTrue(ex.message.contains("Client ID"))
            }
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun refreshLockDedupesConcurrentRefreshesForgetDiscardsInflightAnd403MarksReauth() {
        val refreshCount = AtomicInteger()
        val refreshStarted = CountDownLatch(1)
        val allowRefreshReturn = CountDownLatch(1)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/token") { ex: HttpExchange ->
                val count = refreshCount.incrementAndGet()
                if (count == 2) {
                    refreshStarted.countDown()
                    allowRefreshReturn.await(3, TimeUnit.SECONDS)
                }
                respondJson(ex, 200, """{"access_token":"tok-new-$count","refresh_token":"ref-$count","expires_in":3600}""")
            }
            start()
        }
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val storage = InMemoryStorage()
            val clock = AtomicLong(10_000L)
            val manager = McpOAuthSessionManager(
                storage = storage,
                oauthClient = McpOAuthClient(OkHttpClient(), allowInsecureLoopback = true),
                now = { clock.get() },
            )
            storage.write(
                "srv",
                McpOAuthState(
                    serverUrl = "$base/mcp",
                    authorizationEndpoint = "$base/auth",
                    tokenEndpoint = "$base/token",
                    clientId = "c1",
                    accessToken = "tok-old",
                    refreshToken = "ref-old",
                    expiresAt = 15_000L, // within 60s refresh margin
                ),
            )

            // 4 concurrent callers hit expiring token simultaneously -> only 1 refresh network call!
            val pool = Executors.newFixedThreadPool(4)
            try {
                val barrier = CountDownLatch(1)
                val futures = (1..4).map {
                    pool.submit<String> {
                        barrier.await(2, TimeUnit.SECONDS)
                        manager.resolveAccessToken("srv")
                    }
                }
                barrier.countDown()
                val tokens = futures.map { it.get(5, TimeUnit.SECONDS) }
                assertTrue(tokens.all { it == "tok-new-1" })
                assertEquals(1, refreshCount.get())

                // Trigger 401 refresh while forgetting mid-flight -> stale refresh write-back must NOT resurrect deleted creds
                val inflight = pool.submit<Result<String>> {
                    runCatching { manager.resolveAccessToken("srv", rejectedAccessToken = "tok-new-1") }
                }
                assertTrue(refreshStarted.await(2, TimeUnit.SECONDS))
                manager.forget("srv")
                allowRefreshReturn.countDown()
                val outcome = inflight.get(5, TimeUnit.SECONDS)
                assertTrue(outcome.isFailure)
                assertNull(storage.read("srv"))
            } finally {
                pool.shutdownNow()
            }

            // 403 insufficient_scope sets needsReauth + requiredScope
            val resolver = McpOAuthSessionManager.OAuthMcpAuthResolver("srv2", manager)
            resolver.onForbidden("""Bearer error="insufficient_scope", scope="tasks:write"""")
            val challenge = manager.reauthChallenge("srv2")
            assertNotNull(challenge)
            assertEquals("tasks:write", challenge!!.requiredScope)
            assertFalse(manager.isAuthorized("srv2"))
        } finally {
            server.stop(0)
        }
    }

    private fun respondJson(ex: HttpExchange, code: Int, body: String) {
        ex.responseHeaders.set("Content-Type", "application/json")
        val bytes = body.toByteArray()
        ex.sendResponseHeaders(code, bytes.size.toLong())
        ex.responseBody.use { it.write(bytes) }
    }
}
