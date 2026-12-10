package io.github.icexxl.etax.enhance.mcp.catalog

import io.github.mangi.eta.data.model.McpAuthorizationType
import io.github.mangi.eta.data.model.McpSecretPlacement
import io.github.mangi.eta.data.model.McpServerSetting
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class McpConnectorCatalogTest {
    @Test
    fun all22PresetsHaveValidHttpsUrlsUniqueIdsAndCleanEndpoints() {
        assertEquals(22, McpConnectorCatalog.presets.size)
        val ids = McpConnectorCatalog.presets.map { it.id }
        val zhNames = McpConnectorCatalog.presets.map { it.nameZh }
        assertEquals(ids.size, ids.distinct().size)
        assertEquals(zhNames.size, zhNames.distinct().size)

        McpConnectorCatalog.presets.forEach { preset ->
            val parsed = preset.endpointUrl.toHttpUrlOrNull()
            assertNotNull("Invalid URL for ${preset.id}", parsed)
            assertEquals("Expected https for ${preset.id}", "https", parsed!!.scheme)
            if (preset.authorizationType == McpAuthorizationType.API_KEY) {
                assertTrue("Expected non-blank paramName for ${preset.id}", preset.authConfig.paramName.isNotBlank())
                if (preset.authConfig.placement == McpSecretPlacement.QUERY) {
                    assertNull("Secret param leaked into URL for ${preset.id}", parsed.queryParameter(preset.authConfig.paramName))
                }
            }
        }
    }

    @Test
    fun normalizeEndpointIdentityAndFindByUrlStripQueryAndTrailingSlash() {
        assertEquals(
            "https://mcp.amap.com/mcp",
            McpConnectorCatalog.normalizeEndpointIdentity("HTTPS://MCP.AMAP.COM:443/mcp/?key=secret123#frag"),
        )
        val tencent = McpConnectorCatalog.findByUrl("https://mcp.map.qq.com/mcp/")
        assertNotNull(tencent)
        assertEquals("tencent-lbs", tencent!!.id)

        val miro = McpConnectorCatalog.findByUrl("https://mcp.miro.com")
        assertNotNull(miro)
        assertEquals("miro", miro!!.id)
    }

    @Test
    fun transactionGuardCatchesOrdersAndExemptsReadOnlyQueries() {
        val mcdServer = McpServerSetting(
            id = "s-mcd",
            name = "McDonald's",
            url = "https://mcp.mcd.cn",
            presetId = "mcdonalds",
        )
        assertTrue(McpConnectorCatalog.matchesTransactionGuard(mcdServer, "create_order"))
        assertTrue(McpConnectorCatalog.matchesTransactionGuard(mcdServer, "claim_coupon"))
        assertTrue(McpConnectorCatalog.matchesTransactionGuard(mcdServer, "cancelOrder"))
        assertFalse(McpConnectorCatalog.matchesTransactionGuard(mcdServer, "previewOrder"))
        assertFalse(McpConnectorCatalog.matchesTransactionGuard(mcdServer, "queryOrderDetailInfo"))
        assertFalse(McpConnectorCatalog.matchesTransactionGuard(mcdServer, "list_orders"))
        assertFalse(McpConnectorCatalog.matchesTransactionGuard(mcdServer, "get_nearby_stores"))

        val didiServer = McpServerSetting(
            id = "s-didi",
            name = "DiDi",
            url = "https://mcp.didichuxing.com/mcp-servers",
        )
        assertTrue(McpConnectorCatalog.matchesTransactionGuard(didiServer, "call_car"))
        assertTrue(McpConnectorCatalog.matchesTransactionGuard(didiServer, "submitBooking"))
        assertFalse(McpConnectorCatalog.matchesTransactionGuard(didiServer, "estimate_price"))

        val context7 = McpServerSetting(
            id = "s-c7",
            name = "Context7",
            url = "https://mcp.context7.com/mcp",
            presetId = "context7",
        )
        assertFalse(McpConnectorCatalog.matchesTransactionGuard(context7, "create_order"))
    }
}
