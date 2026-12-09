/*
 * Copyright 2026 wangzan101
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.icexxl.etax.enhance.safety

/**
 * High-risk payment / order / transfer / irreversible action detector.
 * Ported & adapted from wangzan101/mika IrreversibleDetector.kt (Apache-2.0).
 */
internal object PaymentRiskDetector {
    data class RiskAssessment(
        val risky: Boolean,
        val reason: String,
        val matchedLabel: String,
    )

    data class RiskInput(
        val action: String,
        val packageName: String = "",
        val targetText: String = "",
        val targetDesc: String = "",
        val targetViewId: String = "",
        val screenTexts: List<String> = emptyList(),
        val isEditable: Boolean = false,
    )

    fun assess(input: RiskInput): RiskAssessment {
        if (input.isEditable) {
            return RiskAssessment(false, "", "")
        }
        val combinedTarget = listOf(input.targetText, input.targetDesc)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString(" ")
        if (combinedTarget.isEmpty()) {
            return RiskAssessment(false, "", "")
        }
        val normalized = normalize(combinedTarget)

        // Exclude long descriptive prose that happens to mention payment terms.
        if (combinedTarget.length > MAX_ACTION_LABEL_CHARS) {
            return RiskAssessment(false, "", "")
        }
        if (JOB_OR_INFO_EXCLUSIONS.any { normalized.contains(it) }) {
            return RiskAssessment(false, "", "")
        }
        if (CART_EXCLUSIONS.any { normalized.contains(it) }) {
            return RiskAssessment(false, "", "")
        }
        if (STATUS_EXCLUSIONS.any { normalized.contains(it) }) {
            return RiskAssessment(false, "", "")
        }

        val strongMatch = STRONG_KEYWORDS.firstOrNull { normalized.contains(it) }
        if (strongMatch != null) {
            val reason = when {
                strongMatch in TRANSFER_OR_MONEY_WORDS -> "涉及资金转账、红包或提现操作"
                strongMatch in DESTRUCTIVE_WORDS -> "涉及高风险删除或账号变更操作"
                else -> "涉及付款或提交订单操作"
            }
            return RiskAssessment(
                risky = true,
                reason = reason,
                matchedLabel = combinedTarget,
            )
        }

        val viewIdLower = input.targetViewId.lowercase()
        if (RISKY_VIEW_ID_HINTS.any { viewIdLower.contains(it) } &&
            !STATUS_EXCLUSIONS.any { normalized.contains(it) } &&
            normalized.length <= 24
        ) {
            return RiskAssessment(
                risky = true,
                reason = "涉及付款或订单确认控件",
                matchedLabel = combinedTarget,
            )
        }

        if (isGenericConfirmLabel(normalized)) {
            if (hasHighRiskContext(input.packageName, input.screenTexts)) {
                return RiskAssessment(
                    risky = true,
                    reason = "当前处于收银台或订单结算页面，即将提交或确认交易",
                    matchedLabel = combinedTarget,
                )
            }
        }

        return RiskAssessment(false, "", "")
    }

    private fun isGenericConfirmLabel(normalized: String): Boolean {
        if (normalized in GENERIC_CONFIRM_EXACT) return true
        return GENERIC_CONFIRM_PREFIXES.any { prefix ->
            normalized.startsWith(prefix) && normalized.length <= 12
        }
    }

    private fun hasHighRiskContext(
        packageName: String,
        screenTexts: List<String>,
    ): Boolean {
        val joined = screenTexts.joinToString("\n").lowercase()
        if (joined.isBlank()) return false
        val pkg = packageName.lowercase()
        val hasFinancialContextSignal = CONTEXT_FINANCIAL_KEYWORDS.any { joined.contains(it) } ||
            CURRENCY_AMOUNT_REGEX.containsMatchIn(joined)
        if (!hasFinancialContextSignal) return false
        // Exclude pure search / filter / browsing screens that merely show price tags.
        val checkoutOrCashierSignal = CHECKOUT_CONTEXT_KEYWORDS.any { joined.contains(it) } ||
            pkg in PAYMENT_PACKAGES
        return checkoutOrCashierSignal
    }

    private fun normalize(raw: String): String =
        raw.lowercase()
            .replace(Regex("[\\s\\u00A0]+"), "")

    private const val MAX_ACTION_LABEL_CHARS = 48

    private val TRANSFER_OR_MONEY_WORDS = setOf(
        "转账", "确认转账", "立即转账", "去转账",
        "发红包", "塞钱进红包", "发给朋友",
        "提现", "确认提现", "立即提现", "申请提现",
        "充值", "立即充值", "确认充值",
        "transfer", "sendmoney", "withdraw", "topup",
    )

    private val DESTRUCTIVE_WORDS = setOf(
        "确认删除", "彻底删除", "永久删除", "全部删除", "清空回收站",
        "注销账号", "注销账户", "永久注销", "解绑银行卡", "解除绑定",
        "confirmdelete", "deletepermanently", "deleteaccount",
    )

    private val STRONG_KEYWORDS = listOf(
        "立即支付", "确认支付", "去支付", "去付款", "确认付款", "立即付款", "授权并付款",
        "免密支付", "指纹支付", "刷脸支付", "开通免密", "支付定金", "支付尾款", "去买单", "买单",
        "提交订单", "确认订单", "立即下单", "确认下单", "确认购买", "立即购买", "去结算", "结算(", "结算（",
        "开通连续包月", "确认开通", "立即续费", "确认续费", "申请退款", "确认退款",
        "placemyorder", "placeorder", "paynow", "confirmpayment", "confirmpay",
        "submitorder", "proceedtocheckout", "checkout", "completepurchase", "buynow", "confirmpurchase",
    ) + TRANSFER_OR_MONEY_WORDS + DESTRUCTIVE_WORDS

    // Displayed status words or neutral navigation terms that must NEVER trigger payment prompt.
    private val STATUS_EXCLUSIONS = listOf(
        "已支付", "已付款", "待付款", "待支付", "未付款", "未支付",
        "付款方式", "支付方式", "付款记录", "支付记录", "付款码", "收款码",
        "支付密码", "支付设置", "订单详情", "订单记录", "历史订单", "我的订单", "全部订单",
        "查看订单", "订单列表", "订单编号", "交易记录", "账单", "消费明细", "发票",
        "退款进度", "退款记录", "已退款", "退货退款售后",
        "付款人数", "已售", "月销", "人付款",
        "paid", "unpaid", "paymentmethod", "paymenthistory", "orderdetails", "orderhistory",
    )

    private val CART_EXCLUSIONS = listOf(
        "加入购物车", "加购物车", "加入清单", "放入购物车", "addtocart", "addtobag",
    )

    private val JOB_OR_INFO_EXCLUSIONS = listOf(
        "专员", "工程师", "设计师", "产品经理", "招聘", "岗位", "职位", "薪资", "简历",
        "客服", "顾问", "实习", "月薪", "年薪", "recruiter", "engineer",
    )

    private val GENERIC_CONFIRM_EXACT = setOf(
        "确认", "确定", "提交", "同意并继续", "继续", "ok", "confirm", "submit", "pay", "购买", "结算",
    )

    private val GENERIC_CONFIRM_PREFIXES = listOf(
        "确认(", "确定(", "确认￥", "确认¥", "立即(", "提交(", "pay$", "pay¥",
    )

    private val CHECKOUT_CONTEXT_KEYWORDS = listOf(
        "收银台", "确认订单", "提交订单", "实付款", "实付", "应付金额", "总计", "合计",
        "订单总价", "支付金额", "选择支付方式", "确认交易", "付款给", "输入支付密码",
        "cashier", "checkout", "ordertotal", "amountdue", "total:", "subtotal",
    )

    private val CONTEXT_FINANCIAL_KEYWORDS = listOf(
        "支付", "付款", "订单", "实付", "应付", "转账", "红包", "提现", "结算",
        "删除", "注销", "pay", "payment", "order", "total", "transfer", "delete",
    )

    private val PAYMENT_PACKAGES = setOf(
        "com.eg.android.alipaygphone",
        "com.tencent.mm",
        "com.unionpay",
    )

    private val RISKY_VIEW_ID_HINTS = listOf(
        "btn_pay", "pay_btn", "confirm_pay", "submit_order", "btn_submit_order", "checkout_btn",
    )

    private val CURRENCY_AMOUNT_REGEX = Regex("[¥￥$]\\s*\\d+(?:\\.\\d{1,2})?")
}
