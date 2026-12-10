package io.github.icexxl.etax.enhance.mcp.approval

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.json.JSONArray
import org.json.JSONObject

@Serializable
internal data class McpApprovalField(
    val label: String,
    val value: String,
)

@Serializable
internal data class McpApprovalDetails(
    val serverName: String,
    val toolName: String,
    val actionTitle: String,
    val riskLevel: String,
    val fields: List<McpApprovalField> = emptyList(),
    val redactedArgsJson: String = "",
)

internal object McpApprovalArgSummarizer {
    private const val MAX_DEPTH = 5
    private const val MAX_ARRAY_ITEMS = 12
    private const val MAX_FIELDS = 6
    private const val MAX_FIELD_VALUE_CHARS = 120
    private const val MAX_REDACTED_JSON_CHARS = 1500
    const val MAX_DETAILS_JSON_CHARS = 2048

    private val SENSITIVE_KEY_REGEX = Regex(
        "(?i)(token|secret|password|passwd|auth|apikey|api_key|cookie|credential|privatekey|private_key)",
    )

    private val COORDINATE_KEYS = setOf("lat", "lng", "lon", "latitude", "longitude")

    private val CAMEL_SPLIT_REGEX = Regex("([a-z0-9])([A-Z])")

    private val ACTION_LABELS = listOf(
        "create_order" to "创建订单",
        "submit_order" to "提交订单",
        "place_order" to "提交订单",
        "cancel_order" to "取消订单",
        "claim_coupon" to "领取优惠券",
        "redeem_coupon" to "兑换优惠券",
        "call_car" to "发起叫车",
        "dispatch" to "发起叫车",
        "checkout" to "发起结账",
        "pay" to "发起支付",
        "purchase" to "确认购买",
        "book" to "提交预订",
        "reserve" to "提交预约",
        "delete" to "删除操作",
        "remove" to "移除操作",
    )

    private val FIELD_LABEL_MAP = mapOf(
        "productlist" to "商品",
        "products" to "商品",
        "items" to "商品明细",
        "storename" to "门店",
        "shopname" to "门店",
        "deptid" to "门店",
        "couponcode" to "优惠券",
        "couponid" to "优惠券",
        "address" to "地址",
        "origin" to "出发地",
        "startname" to "出发地",
        "destination" to "目的地",
        "endname" to "目的地",
        "amount" to "金额",
        "price" to "价格",
        "totalprice" to "总价",
        "orderid" to "订单号",
        "orderno" to "订单号",
        "title" to "标题",
        "name" to "名称",
        "content" to "内容",
        "text" to "内容",
        "body" to "内容",
        "to" to "接收方",
        "recipient" to "接收方",
        "date" to "日期",
        "time" to "时间",
        "remark" to "备注",
        "note" to "备注",
    )

    private val jsonCodec = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun summarize(
        serverName: String,
        toolName: String,
        toolTitle: String,
        riskLevel: String,
        arguments: JSONObject,
    ): McpApprovalDetails {
        val redacted = redactObject(arguments, depth = 0)
        val rawPretty = redacted.toString(2)
        val boundedPretty = if (rawPretty.length > MAX_REDACTED_JSON_CHARS) {
            rawPretty.take(MAX_REDACTED_JSON_CHARS - 1) + "…"
        } else {
            rawPretty
        }
        val fields = extractBusinessFields(redacted)
        val actionTitle = humanizeActionTitle(toolName, toolTitle)
        return McpApprovalDetails(
            serverName = serverName,
            toolName = toolName,
            actionTitle = actionTitle,
            riskLevel = riskLevel,
            fields = fields,
            redactedArgsJson = boundedPretty,
        )
    }

    fun encodeDetailsBounded(details: McpApprovalDetails): String {
        var current = details
        var encoded = jsonCodec.encodeToString(McpApprovalDetails.serializer(), current)
        if (encoded.length <= MAX_DETAILS_JSON_CHARS) return encoded

        val excess = encoded.length - MAX_DETAILS_JSON_CHARS + 16
        val shortenedJson = current.redactedArgsJson.let { raw ->
            val target = (raw.length - excess).coerceAtLeast(0)
            if (target == 0) "" else raw.take(target - 1) + "…"
        }
        current = current.copy(redactedArgsJson = shortenedJson)
        encoded = jsonCodec.encodeToString(McpApprovalDetails.serializer(), current)
        if (encoded.length <= MAX_DETAILS_JSON_CHARS) return encoded

        var fields = current.fields
        while (encoded.length > MAX_DETAILS_JSON_CHARS && fields.isNotEmpty()) {
            fields = fields.dropLast(1)
            encoded = jsonCodec.encodeToString(
                McpApprovalDetails.serializer(),
                current.copy(fields = fields, redactedArgsJson = ""),
            )
        }
        return encoded.take(MAX_DETAILS_JSON_CHARS)
    }

    fun decodeDetails(raw: String): McpApprovalDetails? {
        if (raw.isBlank()) return null
        return runCatching {
            jsonCodec.decodeFromString(McpApprovalDetails.serializer(), raw)
        }.getOrNull()
    }

    fun humanizeActionTitle(toolName: String, toolTitle: String): String {
        val snake = toolName.trim()
            .replace('-', '_')
            .replace(CAMEL_SPLIT_REGEX, "$1_$2")
            .lowercase()
        ACTION_LABELS.firstOrNull { (key, _) ->
            snake == key || snake.startsWith("${key}_") || snake.endsWith("_$key") || key in snake
        }?.let { return it.second }
        return toolTitle.trim().ifBlank { toolName }
    }

    private fun redactObject(source: JSONObject, depth: Int): JSONObject {
        if (depth >= MAX_DEPTH) return JSONObject().put("_truncated", true)
        val out = JSONObject()
        val keys = source.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val value = source.opt(key)
            if (SENSITIVE_KEY_REGEX.containsMatchIn(key)) {
                out.put(key, "***")
            } else {
                out.put(key, redactValue(value, depth + 1))
            }
        }
        return out
    }

    private fun redactArray(source: JSONArray, depth: Int): JSONArray {
        val out = JSONArray()
        if (depth >= MAX_DEPTH) return out
        val limit = minOf(source.length(), MAX_ARRAY_ITEMS)
        for (i in 0 until limit) {
            out.put(redactValue(source.opt(i), depth + 1))
        }
        return out
    }

    private fun redactValue(value: Any?, depth: Int): Any? = when (value) {
        is JSONObject -> redactObject(value, depth)
        is JSONArray -> redactArray(value, depth)
        else -> value
    }

    private fun extractBusinessFields(redacted: JSONObject): List<McpApprovalField> {
        val candidates = mutableListOf<Pair<String, String>>()
        val keys = redacted.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val rawValue = redacted.opt(key) ?: continue
            if (rawValue == JSONObject.NULL) continue
            val rendered = formatFieldValue(rawValue).trim()
            if (rendered.isNotEmpty()) {
                candidates += key to rendered
            }
        }
        val hasNonCoord = candidates.any { (k, _) -> k.lowercase() !in COORDINATE_KEYS }
        val filtered = if (hasNonCoord) {
            candidates.filterNot { (k, _) -> k.lowercase() in COORDINATE_KEYS }
        } else {
            candidates
        }
        return filtered.take(MAX_FIELDS).map { (key, value) ->
            val label = FIELD_LABEL_MAP[key.lowercase()] ?: key
            val boundedVal = if (value.length > MAX_FIELD_VALUE_CHARS) {
                value.take(MAX_FIELD_VALUE_CHARS - 1) + "…"
            } else {
                value
            }
            McpApprovalField(label = label, value = boundedVal)
        }
    }

    private fun formatFieldValue(value: Any?): String = when (value) {
        null, JSONObject.NULL -> ""
        is JSONArray -> summarizeArray(value)
        is JSONObject -> value.optString("name")
            .ifBlank { value.optString("title") }
            .ifBlank { value.optString("label") }
            .ifBlank { value.toString() }
        else -> value.toString()
    }

    private fun summarizeArray(array: JSONArray): String {
        if (array.length() == 0) return ""
        val parts = mutableListOf<String>()
        val limit = minOf(array.length(), 4)
        for (i in 0 until limit) {
            val elem = array.opt(i)
            val text = when (elem) {
                is JSONObject -> {
                    val itemName = elem.optString("name")
                        .ifBlank { elem.optString("productName") }
                        .ifBlank { elem.optString("title") }
                        .ifBlank { elem.optString("skuCode") }
                    val qty = elem.optInt("amount", elem.optInt("quantity", elem.optInt("count", 0)))
                    when {
                        itemName.isNotBlank() && qty > 0 -> "$itemName ×$qty"
                        itemName.isNotBlank() -> itemName
                        else -> elem.toString()
                    }
                }
                else -> elem?.toString().orEmpty()
            }.trim()
            if (text.isNotEmpty()) parts += text
        }
        if (array.length() > limit) parts += "…"
        return parts.joinToString("、")
    }
}
