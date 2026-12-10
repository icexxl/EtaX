package io.github.icexxl.etax.enhance.mcp.approval

import io.github.mangi.eta.data.model.McpServerSetting
import io.github.mangi.eta.data.model.McpToolDefinition
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class McpRiskEvaluatorAndSummarizerTest {
    @Test
    fun evaluatorFollowsPriorityOrderAndCacheRules() {
        val mcd = McpServerSetting(
            id = "s-mcd",
            name = "McDonald's",
            url = "https://mcp.mcd.cn",
            presetId = "mcdonalds",
        )
        val createOrder = McpToolDefinition(name = "create_order", inputSchemaJson = "{}", readOnlyHint = false)
        val previewOrder = McpToolDefinition(name = "previewOrder", inputSchemaJson = "{}", readOnlyHint = true)
        val deleteAll = McpToolDefinition(name = "wipe_data", inputSchemaJson = "{}", destructiveHint = true)
        val openTool = McpToolDefinition(name = "post_note", inputSchemaJson = "{}", openWorldHint = true)
        val plainUnknown = McpToolDefinition(name = "get_status", inputSchemaJson = "{}")

        // 1. Global switch off bypasses everything
        assertFalse(McpRiskEvaluator.assess(false, mcd, deleteAll).requiresApproval)

        // 2. Per-tool override takes priority over transaction guard / destructive hints
        val overriddenOff = mcd.copy(approvalOverrides = mapOf("create_order" to false))
        assertFalse(McpRiskEvaluator.assess(true, overriddenOff, createOrder).requiresApproval)

        val overriddenOn = mcd.copy(approvalOverrides = mapOf("get_status" to true))
        val manualAssess = McpRiskEvaluator.assess(true, overriddenOn, plainUnknown)
        assertTrue(manualAssess.requiresApproval)
        assertEquals(McpRiskEvaluator.RISK_MANUAL, manualAssess.riskLevel)
        assertTrue(manualAssess.allowSessionCache)

        // 3. Transaction guard is never session-cached
        val guardAssess = McpRiskEvaluator.assess(true, mcd, createOrder)
        assertTrue(guardAssess.requiresApproval)
        assertEquals(McpRiskEvaluator.RISK_GUARD, guardAssess.riskLevel)
        assertFalse(guardAssess.allowSessionCache)
        assertFalse(McpRiskEvaluator.assess(true, mcd, previewOrder).requiresApproval)

        // 4. Destructive is never session-cached
        val destructiveAssess = McpRiskEvaluator.assess(true, mcd, deleteAll)
        assertTrue(destructiveAssess.requiresApproval)
        assertEquals(McpRiskEvaluator.RISK_DESTRUCTIVE, destructiveAssess.riskLevel)
        assertFalse(destructiveAssess.allowSessionCache)

        // 5. Open world / write
        val openAssess = McpRiskEvaluator.assess(true, mcd.copy(presetId = ""), openTool)
        assertTrue(openAssess.requiresApproval)
        assertEquals(McpRiskEvaluator.RISK_OPEN_WORLD, openAssess.riskLevel)
        assertTrue(openAssess.allowSessionCache)

        // 6. Unknown without openWorld/write hints defaults to allow
        assertFalse(McpRiskEvaluator.assess(true, mcd.copy(presetId = ""), plainUnknown).requiresApproval)
    }

    @Test
    fun summarizerRedactsSecretsFiltersCoordsFormatsProductsAndEnforcesBounds() {
        val args = JSONObject()
            .put("storeName", "国贸三期店")
            .put("lat", 39.9087)
            .put("lng", 116.4581)
            .put("api_key", "super-secret-key")
            .put("nested", JSONObject().put("authToken", "tok-999").put("longText", "a".repeat(2_000)))
            .put(
                "productList",
                JSONArray().put(JSONObject().put("productName", "生椰拿铁").put("quantity", 2)),
            )

        val details = McpApprovalArgSummarizer.summarize(
            serverName = "瑞幸咖啡",
            toolName = "create_order",
            toolTitle = "",
            riskLevel = McpRiskEvaluator.RISK_GUARD,
            arguments = args,
        )
        assertEquals("创建订单", details.actionTitle)
        assertTrue(details.redactedArgsJson.contains("\"***\""))
        assertFalse(details.redactedArgsJson.contains("super-secret-key"))
        assertFalse(details.redactedArgsJson.contains("tok-999"))
        assertTrue(details.redactedArgsJson.length <= 1500)
        assertTrue(details.fields.any { it.label == "门店" && it.value == "国贸三期店" })
        assertTrue(details.fields.any { it.label == "商品" && it.value == "生椰拿铁 ×2" })
        assertFalse(details.fields.any { it.label == "lat" || it.label == "lng" })

        val bounded = McpApprovalArgSummarizer.encodeDetailsBounded(details)
        assertTrue(bounded.length <= McpApprovalArgSummarizer.MAX_DETAILS_JSON_CHARS)
        assertNotNull(McpApprovalArgSummarizer.decodeDetails(bounded))
    }
}
