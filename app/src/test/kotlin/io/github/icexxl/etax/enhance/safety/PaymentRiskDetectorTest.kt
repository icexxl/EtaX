package io.github.icexxl.etax.enhance.safety

import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.agent.runtime.ipc.AgentEvent
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PaymentRiskDetectorTest {
    @Test
    fun detectsDirectPaymentOrderTransferAndDeleteKeywords() {
        val samples = listOf(
            "立即支付" to "com.shop.app",
            "确认支付 ¥199" to "com.eg.android.alipaygphone",
            "提交订单" to "com.taobao.taobao",
            "转账给张三" to "com.tencent.mm",
            "发红包" to "com.tencent.mm",
            "确认删除" to "com.example.notes",
            "Place Order" to "com.amazon.mShop",
            "Pay Now" to "com.stripe.demo",
        )
        samples.forEach { (label, pkg) ->
            val res = PaymentRiskDetector.assess(
                PaymentRiskDetector.RiskInput(
                    action = "tap_element",
                    packageName = pkg,
                    targetText = label,
                ),
            )
            assertTrue("Expected risky for '$label'", res.risky)
        }
    }

    @Test
    fun excludesStatusLabelsCartAddJobTitlesAndEditFields() {
        val safeSamples = listOf(
            PaymentRiskDetector.RiskInput(action = "tap_element", targetText = "已支付"),
            PaymentRiskDetector.RiskInput(action = "tap_element", targetText = "待付款"),
            PaymentRiskDetector.RiskInput(action = "tap_element", targetText = "付款记录"),
            PaymentRiskDetector.RiskInput(action = "tap_element", targetText = "订单详情"),
            PaymentRiskDetector.RiskInput(action = "tap_element", targetText = "加入购物车"),
            PaymentRiskDetector.RiskInput(action = "tap_element", targetText = "Add to Cart"),
            PaymentRiskDetector.RiskInput(action = "tap_element", targetText = "资深支付产品经理 · 招聘"),
            PaymentRiskDetector.RiskInput(action = "tap_element", targetText = "确认支付", isEditable = true),
        )
        safeSamples.forEach { input ->
            val res = PaymentRiskDetector.assess(input)
            assertFalse("Expected safe for '${input.targetText}'", res.risky)
        }
    }

    @Test
    fun genericConfirmRequiresCheckoutOrCashierContext() {
        val noContext = PaymentRiskDetector.assess(
            PaymentRiskDetector.RiskInput(
                action = "tap_element",
                packageName = "com.example.reader",
                targetText = "确认",
                screenTexts = listOf("阅读设置", "字体大小", "确认"),
            ),
        )
        assertFalse(noContext.risky)

        val checkoutContext = PaymentRiskDetector.assess(
            PaymentRiskDetector.RiskInput(
                action = "tap_element",
                packageName = "com.shop.app",
                targetText = "确认",
                screenTexts = listOf("收银台", "应付金额", "¥128.00", "确认"),
            ),
        )
        assertTrue(checkoutContext.risky)
    }

    @Test
    fun unattendedContextRejectsWithoutBlocking() {
        val emitted = mutableListOf<AgentEvent>()
        val interceptor = PaymentConfirmationInterceptor(
            runController = AgentRunController(),
            emitEvent = { emitted += it },
            isEnabled = { true },
            isUnattended = { PaymentConfirmationContext.isUnattended },
        )

        val result = PaymentConfirmationContext.withUnattended(true) {
            interceptor.checkBeforeAction(
                PaymentRiskDetector.RiskInput(
                    action = "tap_element",
                    packageName = "com.shop.app",
                    targetText = "立即支付",
                ),
            )
        }

        assertNotNull(result)
        val json = JSONObject(result!!)
        assertFalse(json.getBoolean("ok"))
        assertEquals(PaymentConfirmationInterceptor.CODE_APPROVAL_UNAVAILABLE, json.getString("code"))
        assertTrue(emitted.isEmpty())
    }

    @Test
    fun disabledSettingSkipsConfirmationGate() {
        val interceptor = PaymentConfirmationInterceptor(
            runController = AgentRunController(),
            emitEvent = {},
            isEnabled = { false },
        )
        val result = interceptor.checkBeforeAction(
            PaymentRiskDetector.RiskInput(action = "tap_element", targetText = "立即支付"),
        )
        assertNull(result)
    }
}
