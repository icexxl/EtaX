package io.github.icexxl.etax.enhance.mcp.catalog

import io.github.mangi.eta.data.model.McpAuthConfig
import io.github.mangi.eta.data.model.McpAuthorizationType
import io.github.mangi.eta.data.model.McpSecretPlacement
import io.github.mangi.eta.data.model.McpServerSetting
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal object McpConnectorCatalog {
    private val TRANSACTION_TOOL_PATTERNS = listOf(
        Regex("(?i)(^|[_-])(order|create_order|submit|checkout|pay|purchase|book|reserve|ride|taxi|call_car|dispatch|cancel|redeem|claim|coupon|delete|remove)([_-]|$)"),
        Regex("(?i)(createOrder|submitOrder|placeOrder|checkout|callCar|claimCoupon|cancelOrder|bookHotel|reserveRoom)"),
    )

    private val READ_ONLY_PREFIX_REGEX = Regex(
        "^(?:get|list|query|search|find|fetch|read|show|view|check|preview|estimate|calc|calculate|describe|inspect|browse)(?:[_-]|[A-Z]|$)",
    )

    private val EXPLICIT_WRITE_VERB_REGEX = Regex(
        "(?:^|[_-])(?:create|submit|place|confirm|checkout|pay|purchase|book|reserve|call_car|dispatch|cancel|redeem|claim|delete|remove|update|modify|refund|void)(?:[_-]|$)",
        RegexOption.IGNORE_CASE,
    )

    private val CAMEL_SPLIT_REGEX = Regex("([a-z0-9])([A-Z])")

    val presets: List<McpConnectorPreset> = listOf(
        // --- 免 Key 直连 (2) ---
        McpConnectorPreset(
            id = "context7",
            nameZh = "Context7 文档检索",
            nameEn = "Context7",
            category = McpConnectorCategory.PRODUCTIVITY,
            region = McpConnectorRegion.GLOBAL,
            endpointUrl = "https://mcp.context7.com/mcp",
            authorizationType = McpAuthorizationType.NONE,
            summaryZh = "实时查询主流开源库与框架的最新版官方文档和代码示例，免密钥即开即用。",
            summaryEn = "Up-to-date library docs and code examples without any API key.",
            consoleUrl = "https://context7.com",
        ),
        McpConnectorPreset(
            id = "deepwiki",
            nameZh = "DeepWiki 仓库百科",
            nameEn = "DeepWiki",
            category = McpConnectorCategory.PRODUCTIVITY,
            region = McpConnectorRegion.GLOBAL,
            endpointUrl = "https://mcp.deepwiki.com/mcp",
            authorizationType = McpAuthorizationType.NONE,
            summaryZh = "由 Devin 驱动的开源 GitHub 仓库结构与问答索引，免密钥直连。",
            summaryEn = "Ask questions and inspect architecture wikis for public GitHub repositories.",
            consoleUrl = "https://deepwiki.com",
        ),

        // --- 个人 Key / Token (8) ---
        McpConnectorPreset(
            id = "amap",
            nameZh = "高德地图",
            nameEn = "Amap Maps",
            category = McpConnectorCategory.LIFE_TRAVEL,
            region = McpConnectorRegion.CN,
            endpointUrl = "https://mcp.amap.com/mcp",
            authorizationType = McpAuthorizationType.API_KEY,
            authConfig = McpAuthConfig(
                placement = McpSecretPlacement.QUERY,
                paramName = "key",
                valuePrefix = "",
            ),
            summaryZh = "路径规划、周边 POI 检索、地理编码与天气查询（官方 Streamable HTTP）。",
            summaryEn = "Route planning, POI search, geocoding, and weather via official Amap MCP.",
            consoleUrl = "https://lbs.amap.com/api/mcp-server/gettingstarted",
            guideStepsZh = listOf(
                "登录高德开放平台控制台，进入「应用管理 → 我的应用」创建或选择一个应用。",
                "点击「添加 Key」，服务平台选择「Web 服务」并复制生成的 Key。",
                "将 Key 粘贴到下方输入框（系统将以安全加密方式通过 URL Query ?key= 注入）。",
            ),
            guideStepsEn = listOf(
                "Sign in to Amap Open Platform console and create or select an application.",
                "Add a Web Service API Key and copy it.",
                "Paste the Key below; EtaX stores it encrypted and injects ?key= securely.",
            ),
            secretFieldHintZh = "高德 Web 服务 API Key",
            secretFieldHintEn = "Amap Web Service API Key",
        ),
        McpConnectorPreset(
            id = "baidu-maps",
            nameZh = "百度地图",
            nameEn = "Baidu Maps",
            category = McpConnectorCategory.LIFE_TRAVEL,
            region = McpConnectorRegion.CN,
            endpointUrl = "https://mcp.map.baidu.com/mcp",
            authorizationType = McpAuthorizationType.API_KEY,
            authConfig = McpAuthConfig(
                placement = McpSecretPlacement.QUERY,
                paramName = "ak",
                valuePrefix = "",
            ),
            summaryZh = "地点检索、驾车/公交/步行路线规划、路况及地理编码服务。",
            summaryEn = "Place search, multi-modal routing, traffic, and geocoding via Baidu Maps MCP.",
            consoleUrl = "https://lbsyun.baidu.com/apiconsole/key#/home",
            guideStepsZh = listOf(
                "登录百度地图开放平台控制台，进入「应用管理 → 我的应用」。",
                "创建「服务端」类型应用，勾选常用地点与路线服务后复制 AK。",
                "将 AK 粘贴到下方输入框（系统自动通过 Query ?ak= 注入）。",
            ),
            guideStepsEn = listOf(
                "Open Baidu Maps Open Platform console and open My Apps.",
                "Create a Server-side app and copy its AK token.",
                "Paste the AK below; EtaX stores it encrypted and injects ?ak= automatically.",
            ),
            secretFieldHintZh = "百度地图服务端 AK",
            secretFieldHintEn = "Baidu Maps Server AK",
        ),
        McpConnectorPreset(
            id = "tencent-lbs",
            nameZh = "腾讯位置服务",
            nameEn = "Tencent Location Service",
            category = McpConnectorCategory.LIFE_TRAVEL,
            region = McpConnectorRegion.CN,
            endpointUrl = "https://mcp.map.qq.com/mcp?format=0",
            authorizationType = McpAuthorizationType.API_KEY,
            authConfig = McpAuthConfig(
                placement = McpSecretPlacement.QUERY,
                paramName = "key",
                valuePrefix = "",
            ),
            summaryZh = "POI 搜索、逆地理编码、行政区划与路线计算（官方 ?format=0 端点）。",
            summaryEn = "POI lookup, geocoding, and route calculation via Tencent LBS MCP.",
            consoleUrl = "https://lbs.qq.com/dev/console/application/mine",
            guideStepsZh = listOf(
                "登录腾讯位置服务控制台，进入「应用管理 → 我的应用」创建应用。",
                "为应用创建 Key 并开启 WebServiceAPI 额度。",
                "复制 Key 填入下方即可，保留官方端点所需的 format=0 参数。",
            ),
            guideStepsEn = listOf(
                "Sign in to Tencent Location Service console and create an application.",
                "Generate a Key with WebServiceAPI enabled.",
                "Paste the Key below; EtaX appends it without overwriting ?format=0.",
            ),
            secretFieldHintZh = "腾讯位置服务 Key",
            secretFieldHintEn = "Tencent LBS Key",
        ),
        McpConnectorPreset(
            id = "didi",
            nameZh = "滴滴出行",
            nameEn = "DiDi Ride",
            category = McpConnectorCategory.LIFE_TRAVEL,
            region = McpConnectorRegion.CN,
            endpointUrl = "https://mcp.didichuxing.com/mcp-servers",
            authorizationType = McpAuthorizationType.API_KEY,
            authConfig = McpAuthConfig(
                placement = McpSecretPlacement.QUERY,
                paramName = "key",
                valuePrefix = "",
            ),
            summaryZh = "预估车费、地址解析及叫车下单（下单/取消等敏感动作强制二次确认）。",
            summaryEn = "Fare estimation, location lookup, and ride dispatch with mandatory order approval.",
            consoleUrl = "https://mcp.didichuxing.com",
            guideStepsZh = listOf(
                "访问滴滴出行 MCP 开放平台登录个人账号。",
                "在控制台生成或复制专属个人访问 Key。",
                "填入下方输入框，叫车和取消订单将始终弹出确认卡片。",
            ),
            guideStepsEn = listOf(
                "Visit DiDi MCP open platform and sign in with your account.",
                "Create or copy your personal MCP key.",
                "Paste it below; dispatch and cancellation actions always ask confirmation.",
            ),
            secretFieldHintZh = "滴滴 MCP 访问 Key",
            secretFieldHintEn = "DiDi MCP Key",
            transactionGuard = true,
            approvalToolPatterns = TRANSACTION_TOOL_PATTERNS,
        ),
        McpConnectorPreset(
            id = "mcdonalds",
            nameZh = "麦当劳中国",
            nameEn = "McDonald's CN",
            category = McpConnectorCategory.LIFE_TRAVEL,
            region = McpConnectorRegion.CN,
            endpointUrl = "https://mcp.mcd.cn",
            authorizationType = McpAuthorizationType.BEARER,
            summaryZh = "查询活动日历、优惠券、附近餐厅、菜单与领券（领券/下单默认弹窗确认）。",
            summaryEn = "Browse menus, nearby stores, promos, and vouchers with approval guards.",
            consoleUrl = "https://open.mcd.cn/mcp",
            guideStepsZh = listOf(
                "打开麦当劳中国开放 MCP 页面并扫码登录会员账号。",
                "在控制台中生成个人 MCP Bearer Token。",
                "将 Token 粘贴到下方（以 Bearer Header 加密发送）。",
            ),
            guideStepsEn = listOf(
                "Open McDonald's China MCP portal and sign in.",
                "Generate your personal MCP Bearer Token.",
                "Paste the token below; write/claim actions require user approval.",
            ),
            secretFieldHintZh = "麦当劳 MCP Bearer Token",
            secretFieldHintEn = "McDonald's Bearer Token",
            transactionGuard = true,
            approvalToolPatterns = TRANSACTION_TOOL_PATTERNS,
        ),
        McpConnectorPreset(
            id = "luckin",
            nameZh = "瑞幸咖啡",
            nameEn = "Luckin Coffee",
            category = McpConnectorCategory.LIFE_TRAVEL,
            region = McpConnectorRegion.CN,
            endpointUrl = "https://gwmcp.lkcoffee.com/order/user/mcp",
            authorizationType = McpAuthorizationType.BEARER,
            summaryZh = "查询附近门店、饮品菜单及辅助点单（建单/支付/取消操作强制确认）。",
            summaryEn = "Search stores/menus and place coffee orders with mandatory transaction confirmation.",
            consoleUrl = "https://lkcoffee.com",
            guideStepsZh = listOf(
                "通过瑞幸官方 AI 点餐开放入口获取个人 MCP 用户 Token。",
                "确认端点地址对应你的账号授权区域。",
                "在下方输入 Token；实际下单操作必须经由你本人点击确认。",
            ),
            guideStepsEn = listOf(
                "Obtain your personal MCP Bearer Token from Luckin's official portal.",
                "Paste the token below.",
                "Order creation and payment actions always require manual confirmation.",
            ),
            secretFieldHintZh = "瑞幸用户 MCP Token",
            secretFieldHintEn = "Luckin MCP Bearer Token",
            transactionGuard = true,
            approvalToolPatterns = TRANSACTION_TOOL_PATTERNS,
        ),
        McpConnectorPreset(
            id = "fliggy",
            nameZh = "飞猪 FlyAI",
            nameEn = "Fliggy FlyAI",
            category = McpConnectorCategory.LIFE_TRAVEL,
            region = McpConnectorRegion.CN,
            endpointUrl = "https://flyai.open.fliggy.com/mcp",
            authorizationType = McpAuthorizationType.BEARER,
            summaryZh = "机票、酒店、火车票及门票比价搜索与预订助手（预订类操作强制确认）。",
            summaryEn = "Flights, hotels, trains, and attractions search & booking with approval guards.",
            consoleUrl = "https://open.fliggy.com",
            guideStepsZh = listOf(
                "登录飞猪开放平台 FlyAI MCP 控制台。",
                "生成或复制个人授权 Bearer Token。",
                "粘贴到下方即可启用，搜索直行、预订强制二次确认。",
            ),
            guideStepsEn = listOf(
                "Sign in to Fliggy Open Platform FlyAI MCP console.",
                "Create and copy your Bearer Token.",
                "Paste below; booking actions always require explicit user confirmation.",
            ),
            secretFieldHintZh = "飞猪 FlyAI Bearer Token",
            secretFieldHintEn = "Fliggy FlyAI Bearer Token",
            transactionGuard = true,
            approvalToolPatterns = TRANSACTION_TOOL_PATTERNS,
        ),
        McpConnectorPreset(
            id = "rollinggo",
            nameZh = "RollingGo 酒店",
            nameEn = "RollingGo",
            category = McpConnectorCategory.LIFE_TRAVEL,
            region = McpConnectorRegion.GLOBAL,
            endpointUrl = "https://mcp.rollinggo.ai/mcp",
            authorizationType = McpAuthorizationType.BEARER,
            summaryZh = "全球酒店比价检索、房型库存查询与预订服务（预订/取消动作强制确认）。",
            summaryEn = "Global hotel search, availability check, and booking with approval guards.",
            consoleUrl = "https://rollinggo.ai",
            guideStepsZh = listOf(
                "在 RollingGo 账户设置中获取个人 API / MCP Token。",
                "将 Token 粘贴到下方输入框。",
                "房型查询免打扰放行，涉及下单预订会先弹窗确认明细。",
            ),
            guideStepsEn = listOf(
                "Create a personal MCP Token in your RollingGo account.",
                "Paste the token below.",
                "Booking and cancellation tools require explicit confirmation.",
            ),
            secretFieldHintZh = "RollingGo Bearer Token",
            secretFieldHintEn = "RollingGo Bearer Token",
            transactionGuard = true,
            approvalToolPatterns = TRANSACTION_TOOL_PATTERNS,
        ),

        // --- OAuth 2.1 + DCR (12) ---
        McpConnectorPreset(
            id = "dida365",
            nameZh = "滴答清单（中国版）",
            nameEn = "Dida365",
            category = McpConnectorCategory.PRODUCTIVITY,
            region = McpConnectorRegion.CN,
            endpointUrl = "https://mcp.dida365.com/mcp",
            authorizationType = McpAuthorizationType.OAUTH2,
            summaryZh = "管理待办事项、清单项目、四象限日程与任务提醒（支持 OAuth 2.1 一键登录）。",
            summaryEn = "Manage tasks, lists, and schedules via Dida365 official OAuth 2.1 MCP.",
            consoleUrl = "https://dida365.com",
        ),
        McpConnectorPreset(
            id = "variflight",
            nameZh = "飞常准",
            nameEn = "VariFlight",
            category = McpConnectorCategory.LIFE_TRAVEL,
            region = McpConnectorRegion.CN,
            endpointUrl = "https://ai.variflight.com/servers/aviation/mcp",
            authorizationType = McpAuthorizationType.OAUTH2,
            summaryZh = "实时航班动态、准点率、机场天气、延误分析与舒适度查询。",
            summaryEn = "Real-time flight tracking, punctuality stats, airport weather, and delay insights.",
            consoleUrl = "https://ai.variflight.com",
        ),
        McpConnectorPreset(
            id = "notion",
            nameZh = "Notion",
            nameEn = "Notion",
            category = McpConnectorCategory.NOTES,
            region = McpConnectorRegion.GLOBAL,
            endpointUrl = "https://mcp.notion.com/mcp",
            authorizationType = McpAuthorizationType.OAUTH2,
            summaryZh = "检索、阅读并更新工作区页面与数据库，写入操作受审批护栏保护。",
            summaryEn = "Search, read, and edit Notion pages and databases via official OAuth 2.1 MCP.",
            consoleUrl = "https://www.notion.so",
        ),
        McpConnectorPreset(
            id = "todoist",
            nameZh = "Todoist",
            nameEn = "Todoist",
            category = McpConnectorCategory.PRODUCTIVITY,
            region = McpConnectorRegion.GLOBAL,
            endpointUrl = "https://ai.todoist.net/mcp",
            authorizationType = McpAuthorizationType.OAUTH2,
            summaryZh = "创建与管理个人任务、项目分区、截止时间与优先级。",
            summaryEn = "Organize Todoist tasks, projects, due dates, and priorities via OAuth 2.1 MCP.",
            consoleUrl = "https://todoist.com",
        ),
        McpConnectorPreset(
            id = "ticktick",
            nameZh = "TickTick（国际版）",
            nameEn = "TickTick",
            category = McpConnectorCategory.PRODUCTIVITY,
            region = McpConnectorRegion.GLOBAL,
            endpointUrl = "https://mcp.ticktick.com/mcp",
            authorizationType = McpAuthorizationType.OAUTH2,
            summaryZh = "连接 TickTick 国际版任务与清单，实现跨端日程同步与任务创建。",
            summaryEn = "Connect your TickTick account with OAuth 2.1 for task and list management.",
            consoleUrl = "https://ticktick.com",
        ),
        McpConnectorPreset(
            id = "canva",
            nameZh = "Canva 可画",
            nameEn = "Canva",
            category = McpConnectorCategory.DESIGN_STORAGE,
            region = McpConnectorRegion.GLOBAL,
            endpointUrl = "https://mcp.canva.com/mcp",
            authorizationType = McpAuthorizationType.OAUTH2,
            summaryZh = "搜索 Canva 模板与设计作品、读取品牌资产并生成/导出设计。",
            summaryEn = "Search designs, access brand assets, and generate exports via Canva MCP.",
            consoleUrl = "https://www.canva.com",
        ),
        McpConnectorPreset(
            id = "dropbox",
            nameZh = "Dropbox",
            nameEn = "Dropbox",
            category = McpConnectorCategory.DESIGN_STORAGE,
            region = McpConnectorRegion.GLOBAL,
            endpointUrl = "https://mcp.dropbox.com/mcp",
            authorizationType = McpAuthorizationType.OAUTH2,
            summaryZh = "检索并阅读 Dropbox 云端文件与目录内容（修改操作受审批保护）。",
            summaryEn = "Search, list, and inspect files in Dropbox via official OAuth 2.1 MCP.",
            consoleUrl = "https://www.dropbox.com",
        ),
        McpConnectorPreset(
            id = "miro",
            nameZh = "Miro",
            nameEn = "Miro",
            category = McpConnectorCategory.DESIGN_STORAGE,
            region = McpConnectorRegion.GLOBAL,
            endpointUrl = "https://mcp.miro.com/",
            authorizationType = McpAuthorizationType.OAUTH2,
            summaryZh = "访问并检索 Miro 协作白板、便签卡片、流程图与团队空间。",
            summaryEn = "Explore and update Miro boards, sticky notes, and diagrams via OAuth 2.1 MCP.",
            consoleUrl = "https://miro.com",
        ),
        McpConnectorPreset(
            id = "readwise",
            nameZh = "Readwise / Reader",
            nameEn = "Readwise",
            category = McpConnectorCategory.NOTES,
            region = McpConnectorRegion.GLOBAL,
            endpointUrl = "https://mcp2.readwise.io/mcp",
            authorizationType = McpAuthorizationType.OAUTH2,
            summaryZh = "查询阅读高亮笔记、书籍摘录与稍后阅读文章库。",
            summaryEn = "Query highlights, notes, and Reader saved articles via official OAuth 2.1 MCP.",
            consoleUrl = "https://readwise.io",
        ),
        McpConnectorPreset(
            id = "airtable",
            nameZh = "Airtable",
            nameEn = "Airtable",
            category = McpConnectorCategory.DESIGN_STORAGE,
            region = McpConnectorRegion.GLOBAL,
            endpointUrl = "https://mcp.airtable.com/mcp",
            authorizationType = McpAuthorizationType.OAUTH2,
            summaryZh = "检索多维表格底座、记录数据，写入与删除受运行时确认保护。",
            summaryEn = "Query and manage Airtable bases and records with approval guardrails.",
            consoleUrl = "https://airtable.com",
        ),
        McpConnectorPreset(
            id = "linear",
            nameZh = "Linear",
            nameEn = "Linear",
            category = McpConnectorCategory.PRODUCTIVITY,
            region = McpConnectorRegion.GLOBAL,
            endpointUrl = "https://mcp.linear.app/mcp",
            authorizationType = McpAuthorizationType.OAUTH2,
            summaryZh = "查询与管理研发 Issue、项目里程碑、周期与团队状态。",
            summaryEn = "Search and manage Linear issues, cycles, and projects via OAuth 2.1 MCP.",
            consoleUrl = "https://linear.app",
        ),
        McpConnectorPreset(
            id = "huggingface",
            nameZh = "Hugging Face",
            nameEn = "Hugging Face",
            category = McpConnectorCategory.PRODUCTIVITY,
            region = McpConnectorRegion.GLOBAL,
            endpointUrl = "https://huggingface.co/mcp",
            authorizationType = McpAuthorizationType.OAUTH2,
            summaryZh = "检索模型库、数据集、Spaces、论文详情与社区文档。",
            summaryEn = "Search Hugging Face models, datasets, papers, and Spaces via OAuth 2.1 MCP.",
            consoleUrl = "https://huggingface.co",
        ),
    )

    fun findById(presetId: String): McpConnectorPreset? {
        val clean = presetId.trim()
        if (clean.isEmpty()) return null
        return presets.firstOrNull { it.id == clean }
    }

    fun findByUrl(rawUrl: String): McpConnectorPreset? {
        val normalized = normalizeEndpointIdentity(rawUrl)
        if (normalized.isEmpty()) return null
        return presets.firstOrNull { normalizeEndpointIdentity(it.endpointUrl) == normalized }
    }

    fun resolveForServer(server: McpServerSetting): McpConnectorPreset? =
        findById(server.presetId) ?: findByUrl(server.url)

    fun normalizeEndpointIdentity(rawUrl: String): String {
        val parsed = rawUrl.trim().toHttpUrlOrNull() ?: return rawUrl.trim().lowercase().trimEnd('/')
        val isDefaultPort = (parsed.scheme == "https" && parsed.port == 443) ||
            (parsed.scheme == "http" && parsed.port == 80)
        val authority = if (isDefaultPort) parsed.host else "${parsed.host}:${parsed.port}"
        val path = parsed.encodedPath.trimEnd('/')
        return "${parsed.scheme.lowercase()}://${authority.lowercase()}$path"
    }

    fun matchesTransactionGuard(server: McpServerSetting, toolName: String): Boolean {
        val preset = resolveForServer(server) ?: return false
        if (!preset.transactionGuard) return false
        val patterns = preset.approvalToolPatterns.ifEmpty { TRANSACTION_TOOL_PATTERNS }
        val normalizedSnake = toolName.trim()
            .replace(CAMEL_SPLIT_REGEX, "$1_$2")
            .lowercase()
        val matchedPattern = patterns.any { it.containsMatchIn(toolName) || it.containsMatchIn(normalizedSnake) }
        if (!matchedPattern) return false
        val readOnlyMatch = READ_ONLY_PREFIX_REGEX.containsMatchIn(toolName.trim())
        val explicitWriteMatch = EXPLICIT_WRITE_VERB_REGEX.containsMatchIn(normalizedSnake)
        if (readOnlyMatch && !explicitWriteMatch) return false
        return true
    }
}
