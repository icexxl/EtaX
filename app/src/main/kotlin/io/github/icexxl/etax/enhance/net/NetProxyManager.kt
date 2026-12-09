/*
 * Copyright 2026 wangzan101
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.icexxl.etax.enhance.net

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.HttpAuthHandler
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.safeLogType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.Authenticator
import okhttp3.Credentials
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.PasswordAuthentication
import java.net.Proxy
import java.net.ProxySelector
import java.net.Socket
import java.net.SocketAddress
import java.net.URI
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger

/**
 * Unified global network proxy manager driving:
 * - OkHttp dynamic ProxySelector + 407 Proxy-Authorization Authenticator
 * - AndroidX WebView ProxyController + 407 HttpAuthHandler
 * - PRoot / Chroot clean-env (`env -i`) HTTP_PROXY / HTTPS_PROXY / ALL_PROXY / NO_PROXY
 *
 * Ported & adapted from wangzan101/mika NetProxy.kt (Apache-2.0).
 */
internal object NetProxyManager {
    private const val FILE_NAME = "etax_net_proxy.bin"
    private const val MAX_WEBVIEW_AUTH_RETRIES = 2

    @Volatile
    private var appFilesDir: File? = null

    private val store = NetProxyStore { appFilesDir?.let { File(it, FILE_NAME) } }
    private val _config = MutableStateFlow(NetProxyConfig())
    val configFlow: StateFlow<NetProxyConfig> = _config.asStateFlow()

    @Volatile
    private var onPoolEvict: (() -> Unit)? = null
    @Volatile
    private var webViewProxyOverridden = false
    private val webViewAuthRetries = AtomicInteger(0)

    fun init(context: Context) {
        val dir = context.applicationContext.filesDir
        if (dir != null && dir != appFilesDir) {
            appFilesDir = dir
            val loaded = store.load()
            _config.value = loaded
            syncSocksJavaAuthenticator(loaded)
        }
    }

    fun registerConnectionPoolEvictor(evict: () -> Unit) {
        onPoolEvict = evict
    }

    fun currentConfig(): NetProxyConfig = _config.value

    fun updateConfig(config: NetProxyConfig): Boolean {
        val normalized = config.copy(
            host = ProxyAddress.normalizeHost(config.host),
            port = config.port.coerceIn(1, 65535),
        )
        val saved = store.save(normalized)
        _config.value = normalized
        webViewAuthRetries.set(0)
        syncSocksJavaAuthenticator(normalized)
        runCatching { onPoolEvict?.invoke() }
        runCatching { applyWebViewProxy() }
        runCatching { AndroidAgentLogger.info("Updated unified net proxy: ${normalized.redactedSummary()}") }
        return saved
    }

    val proxySelector: ProxySelector = object : ProxySelector() {
        override fun select(uri: URI?): List<Proxy> {
            val cfg = _config.value
            val addr = cfg.validatedAddress() ?: return listOf(Proxy.NO_PROXY)
            if (LocalHosts.isBypassed(uri?.host, cfg.bypassHosts)) {
                return listOf(Proxy.NO_PROXY)
            }
            return listOf(addr.toJavaProxy())
        }

        override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) {
            AndroidAgentLogger.warnThrottled("net_proxy_connect_failed") {
                "Proxy connection failed for host=${uri?.host.orEmpty()} type=${ioe?.safeLogType().orEmpty()}"
            }
        }
    }

    val proxyAuthenticator: Authenticator = Authenticator { _: Route?, response: Response ->
        val cfg = _config.value
        if (!cfg.enabled || cfg.type != NetProxyType.HTTP || cfg.username.isBlank()) {
            return@Authenticator null
        }
        if (response.request.header("Proxy-Authorization") != null) {
            return@Authenticator null
        }
        val credential = Credentials.basic(cfg.username.trim(), cfg.password)
        val builder: Request.Builder = response.request.newBuilder()
        builder.header("Proxy-Authorization", credential).build()
    }

    fun resetWebViewAuthRetries() {
        webViewAuthRetries.set(0)
    }

    fun applyWebViewProxy(executor: Executor = Executor { it.run() }) {
        val cfg = _config.value
        val addr = cfg.validatedAddress()
        val webViewApplicable = addr != null && !(addr.type == NetProxyType.SOCKS5 && cfg.username.isNotBlank())
        if (!webViewApplicable && !webViewProxyOverridden) return

        val mainLooper = runCatching { Looper.getMainLooper() }.getOrNull()
        if (mainLooper != null && Looper.myLooper() != mainLooper) {
            Handler(mainLooper).post {
                runCatching { applyWebViewProxy(executor) }
            }
            return
        }

        val supported = runCatching {
            WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)
        }.getOrDefault(false)
        if (!supported) return

        val controller = runCatching { ProxyController.getInstance() }.getOrNull() ?: return
        if (!webViewApplicable) {
            if (webViewProxyOverridden) {
                runCatching { controller.clearProxyOverride(executor) {} }
            }
            webViewProxyOverridden = false
            return
        }
        val activeAddr = addr
        val rules = if (activeAddr.type == NetProxyType.SOCKS5) {
            listOf(
                activeAddr.toSafeUriString(),
                activeAddr.toSafeUriString().replaceFirst("socks5://", "socks://"),
            )
        } else {
            listOf(activeAddr.toSafeUriString())
        }
        val bypassRules = LocalHosts.buildWebViewBypassRules(cfg.bypassHosts)
        var lastError: Throwable? = null
        for (rule in rules) {
            val builder = ProxyConfig.Builder()
                .addProxyRule(rule)
                .bypassSimpleHostnames()
            bypassRules.forEach(builder::addBypassRule)
            val result = runCatching {
                controller.setProxyOverride(builder.build(), executor) {}
            }
            if (result.isSuccess) {
                webViewProxyOverridden = true
                return
            }
            lastError = result.exceptionOrNull()
        }
        lastError?.let { err ->
            AndroidAgentLogger.warnThrottled("net_proxy_webview_override_failed") {
                "WebView proxy override failed: type=${err.safeLogType()}"
            }
        }
    }

    fun handleWebViewProxyAuth(
        handler: HttpAuthHandler,
        host: String?,
        realm: String?,
    ): Boolean {
        val cfg = _config.value
        val addr = cfg.validatedAddress() ?: return false
        if (cfg.type != NetProxyType.HTTP || cfg.username.isBlank()) return false
        val normalizedHost = host.orEmpty().trim().removeSurrounding("[", "]")
        val addrHost = addr.host.removeSurrounding("[", "]")
        val hostMatch = normalizedHost.equals(addrHost, ignoreCase = true) ||
            realm.orEmpty().contains(addrHost, ignoreCase = true)
        if (!hostMatch) return false
        if (webViewAuthRetries.incrementAndGet() > MAX_WEBVIEW_AUTH_RETRIES) {
            return false
        }
        handler.proceed(cfg.username.trim(), cfg.password)
        return true
    }

    fun envVarEntries(): List<Pair<String, String>> {
        val cfg = _config.value
        val addr = cfg.validatedAddress() ?: return emptyList()
        val envUrl = addr.toEnvUrl(cfg.username, cfg.password)
        val noProxy = LocalHosts.buildNoProxyEnv(cfg.bypassHosts)
        return listOf(
            "HTTP_PROXY" to envUrl,
            "HTTPS_PROXY" to envUrl,
            "ALL_PROXY" to envUrl,
            "http_proxy" to envUrl,
            "https_proxy" to envUrl,
            "all_proxy" to envUrl,
            "NO_PROXY" to noProxy,
            "no_proxy" to noProxy,
        )
    }

    fun shellEnvAssignments(): List<String> =
        envVarEntries().map { (k, v) -> "$k=${shellSingleQuote(v)}" }

    fun shellEnvPrefix(): String {
        val list = shellEnvAssignments()
        return if (list.isEmpty()) "" else list.joinToString(" ") + " "
    }

    fun testConnectivity(
        config: NetProxyConfig,
        timeoutMs: Int = 4_000,
    ): Result<Long> = runCatching {
        val addr = ProxyAddress.parse(config.type, config.host, config.port)
            ?: throw IllegalArgumentException("代理地址或端口无效")
        val started = System.nanoTime()
        Socket().use { socket ->
            socket.connect(InetSocketAddress(addr.host, addr.port), timeoutMs)
        }
        ((System.nanoTime() - started) / 1_000_000L).coerceAtLeast(1L)
    }

    private fun shellSingleQuote(value: String): String =
        "'" + value.replace("'", "'\"'\"'") + "'"

    private fun syncSocksJavaAuthenticator(cfg: NetProxyConfig) {
        val addr = cfg.validatedAddress()
        if (addr != null && cfg.type == NetProxyType.SOCKS5 && cfg.username.isNotBlank()) {
            java.net.Authenticator.setDefault(
                object : java.net.Authenticator() {
                    override fun getPasswordAuthentication(): PasswordAuthentication? {
                        if (requestorType != RequestorType.PROXY) return null
                        return PasswordAuthentication(cfg.username.trim(), cfg.password.toCharArray())
                    }
                },
            )
        } else {
            java.net.Authenticator.setDefault(null)
        }
    }
}
