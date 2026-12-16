package io.github.icexxl.etax.channel.openclaw

import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.BitmapFactory
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.text.selection.SelectionContainer
import io.github.mangi.eta.ui.components.rememberSymbolVector
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.icexxl.etax.host.EtaXHost.toUi
import io.github.icexxl.etax.ui.components.openClawInputSurface
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.voice.ui.EtaSpeechPhase
import io.github.mangi.eta.data.repository.SpeechSettingsRepository
import io.github.mangi.eta.ui.IncomingShareRequest
import io.github.mangi.eta.ui.app.LocalGlassPageBackdrop
import io.github.mangi.eta.ui.components.LocalChatImagePreviewer
import io.github.mangi.eta.ui.components.SpeechDictationButton
import io.github.mangi.eta.ui.components.SpeechInputFeedback
import io.github.mangi.eta.ui.components.SpeechPlaybackHost
import io.github.mangi.eta.ui.components.SpeechReadAloudButton
import io.github.mangi.eta.ui.components.StatusError
import io.github.mangi.eta.ui.components.TopLayer
import io.github.mangi.eta.ui.components.captureGlassBackdrop
import io.github.mangi.eta.ui.components.chat.AgentContextUsageButton
import io.github.mangi.eta.ui.components.chat.AnswerActionButton
import io.github.mangi.eta.ui.components.chat.BottomFollowDecision
import io.github.mangi.eta.ui.components.chat.ChatActionIcons
import io.github.mangi.eta.ui.components.chat.rememberInputBarPopupLayout
import io.github.mangi.eta.ui.components.chat.resolveBottomFollowDecision
import io.github.mangi.eta.ui.components.chat.smoothBottomFollowStep
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.components.rememberGlassBackdrop
import io.github.mangi.eta.ui.components.rememberSpeechInput
import io.github.mangi.eta.ui.markdown.EditorialLineHeightStyle
import io.github.mangi.eta.ui.markdown.MarkdownTone
import io.github.mangi.eta.ui.markdown.StaticMarkdown
import io.github.mangi.eta.ui.markdown.StreamingMarkdown
import io.github.mangi.eta.ui.markdown.StreamingMarkdownState
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.glass.GlassPopupItem
import top.yukonga.miuix.kmp.glass.GlassPopupSizing
import top.yukonga.miuix.kmp.glass.GlassTransformPopup
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.glass.glassPopupAnchor
import top.yukonga.miuix.kmp.glass.glassPopupAnchorContent
import top.yukonga.miuix.kmp.glass.rememberGlassPopupAnchor
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Add
import top.yukonga.miuix.kmp.icon.symbol.ArrowDown
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.icon.symbol.CollapseList
import top.yukonga.miuix.kmp.icon.symbol.Download
import top.yukonga.miuix.kmp.icon.symbol.ExpandList
import top.yukonga.miuix.kmp.icon.symbol.File
import top.yukonga.miuix.kmp.icon.symbol.Image
import top.yukonga.miuix.kmp.icon.symbol.Search
import top.yukonga.miuix.kmp.icon.symbol.Send
import top.yukonga.miuix.kmp.icon.symbol.Share
import top.yukonga.miuix.kmp.icon.symbol.TakePhoto
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * OpenClaw 模式的主区域：当前会话的消息流 + 输入栏。
 *
 * 连接配置、agent 与会话选择都在侧栏完成；这里只负责对话本身。
 */
@Composable
internal fun OpenClawChatScreen(
    store: OpenClawHomeStore,
    modifier: Modifier = Modifier,
    topInset: Dp = 0.dp,
    incomingShare: IncomingShareRequest? = null,
    onIncomingShareConsumed: () -> Unit = {},
    searchOpen: Boolean = false,
    onCloseSearch: () -> Unit = {},
) {
    val state by store.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val uploadScope = rememberCoroutineScope()
    // Separate drafts prevent attachments selected for A being sent to B.
    val draft = androidx.compose.runtime.key(state.currentSessionKey) { rememberTextFieldState() }
    var pendingAttachments by remember(state.currentSessionKey) {
        mutableStateOf<List<OpenClawPendingAttachment>>(emptyList())
    }
    var readingAttachment by remember(state.currentSessionKey) { mutableStateOf(false) }
    var pickerSession by remember { mutableStateOf<String?>(null) }
    var pendingCameraCapture by remember { mutableStateOf<Pair<String, File>?>(null) }
    val currentSession = rememberUpdatedState(state.currentSessionKey)
    val latestPendingAttachments = rememberUpdatedState(pendingAttachments)
    val listState = rememberLazyListState()

    fun stageUris(uris: List<Uri>, targetSession: String) {
        if (uris.isEmpty()) return
        val existingCount = latestPendingAttachments.value.size
        val remainingSlots = (MAX_PENDING_ATTACHMENTS - existingCount).coerceAtLeast(0)
        if (remainingSlots <= 0) {
            Toast.makeText(context, "单次最多添加 $MAX_PENDING_ATTACHMENTS 个附件", Toast.LENGTH_SHORT).show()
            return
        }
        val toRead = uris.take(remainingSlots)
        if (uris.size > remainingSlots) {
            Toast.makeText(context, "单次最多添加 $MAX_PENDING_ATTACHMENTS 个附件，已截取前 $remainingSlots 个", Toast.LENGTH_SHORT).show()
        }
        readingAttachment = true
        uploadScope.launch {
            try {
                val staged = mutableListOf<OpenClawPendingAttachment>()
                val resolver = context.contentResolver
                for (uri in toRead) {
                    var name = uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "file"
                    runCatching {
                        resolver.query(
                            uri,
                            arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
                            null,
                            null,
                            null,
                        )?.use { cursor ->
                            if (cursor.moveToFirst()) name = cursor.getString(0) ?: name
                        }
                    }
                    val detectedMime = resolver.getType(uri)?.takeIf { it.isNotBlank() }
                        ?: OpenClawMedia.mimeOf(name)
                    if (OpenClawMedia.extensionOf(name).isEmpty() && detectedMime.startsWith("image/")) {
                        val ext = detectedMime.substringAfter('/', "jpg").substringBefore(';')
                        name = "$name.$ext"
                    }
                    val bytes = withContext(Dispatchers.IO) {
                        runCatching {
                            resolver.openInputStream(uri)?.use { it.readNBytes(MAX_ATTACHMENT_BYTES + 1) }
                        }.getOrNull()
                    }
                    if (bytes == null) {
                        Toast.makeText(context, "读取 $name 失败", Toast.LENGTH_SHORT).show()
                        continue
                    }
                    if (bytes.size > MAX_ATTACHMENT_BYTES) {
                        Toast.makeText(context, "$name 超过 64MB", Toast.LENGTH_SHORT).show()
                        continue
                    }
                    val thumb = if (detectedMime.startsWith("image/") || OpenClawMedia.isImage(name)) {
                        withContext(Dispatchers.IO) { decodeThumbnailBitmap(bytes) }
                    } else null
                    val cachedFile = OpenClawMedia.saveLocalAttachment(context, name, bytes)
                    staged.add(
                        OpenClawPendingAttachment(
                            name = name,
                            mime = detectedMime,
                            bytes = bytes,
                            previewBitmap = thumb,
                            localPath = cachedFile?.absolutePath,
                        ),
                    )
                }
                if (staged.isNotEmpty() && currentSession.value == targetSession) {
                    pendingAttachments = (pendingAttachments + staged).take(MAX_PENDING_ATTACHMENTS)
                }
            } finally {
                if (currentSession.value == targetSession) readingAttachment = false
            }
        }
    }

    val photoPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(MAX_PENDING_ATTACHMENTS),
    ) { uris ->
        val selectedSession = pickerSession ?: return@rememberLauncherForActivityResult
        if (currentSession.value != selectedSession) return@rememberLauncherForActivityResult
        stageUris(uris, selectedSession)
    }

    val filePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        val selectedSession = pickerSession ?: return@rememberLauncherForActivityResult
        if (currentSession.value != selectedSession) return@rememberLauncherForActivityResult
        stageUris(uris, selectedSession)
    }

    val cameraLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.TakePicture(),
    ) { success ->
        val capture = pendingCameraCapture
        pendingCameraCapture = null
        if (capture == null) return@rememberLauncherForActivityResult
        val (selectedSession, file) = capture
        if (!success || currentSession.value != selectedSession) {
            runCatching { file.delete() }
            return@rememberLauncherForActivityResult
        }
        readingAttachment = true
        uploadScope.launch {
            try {
                val bytes = withContext(Dispatchers.IO) {
                    runCatching { file.readBytes() }.getOrNull()
                }
                if (bytes != null && bytes.size <= MAX_ATTACHMENT_BYTES && currentSession.value == selectedSession) {
                    val thumb = withContext(Dispatchers.IO) { decodeThumbnailBitmap(bytes) }
                    val cachedFile = OpenClawMedia.saveLocalAttachment(context, file.name, bytes)
                    pendingAttachments = (
                        pendingAttachments + OpenClawPendingAttachment(
                            name = file.name,
                            mime = "image/jpeg",
                            bytes = bytes,
                            previewBitmap = thumb,
                            localPath = cachedFile?.absolutePath,
                        )
                        ).take(MAX_PENDING_ATTACHMENTS)
                }
            } finally {
                runCatching { file.delete() }
                if (currentSession.value == selectedSession) readingAttachment = false
            }
        }
    }

    // 系统分享直达 OpenClaw：等待活动会话就绪（如尚无会话则新建），再将分享的文字与附件注入输入区。
    LaunchedEffect(
        incomingShare,
        state.currentSessionKey,
        state.currentAgentId,
        state.agents.size,
        state.sessions.size,
        state.isLoadingSessions,
    ) {
        val share = incomingShare ?: return@LaunchedEffect
        val targetSession = state.currentSessionKey
        if (targetSession == null) {
            if (state.currentAgentId.isNotBlank() && !state.isLoadingSessions) {
                val firstSession = state.sessions.firstOrNull()?.sessionKey
                if (firstSession != null) {
                    store.selectSession(firstSession)
                } else if (state.agents.isNotEmpty()) {
                    store.newSession(state.currentAgentId)
                }
            }
            return@LaunchedEffect
        }
        val sharedText = share.text?.trim().orEmpty()
        if (sharedText.isNotEmpty()) {
            val existing = draft.text.toString()
            val mergedText = if (existing.isBlank()) sharedText else "$existing\n$sharedText"
            draft.setTextAndPlaceCursorAtEnd(mergedText)
        }
        val sharedUris = share.uris.mapNotNull { raw -> runCatching { raw.toUri() }.getOrNull() }
        if (sharedUris.isNotEmpty()) {
            stageUris(sharedUris, targetSession)
        }
        onIncomingShareConsumed()
    }
    val lastMessageId = state.messages.lastOrNull()?.id
    var previousLastMessageId by remember { mutableStateOf<String?>(null) }
    val hasLivePreview = (state.liveActive || state.liveFinishing) &&
        (state.liveText.isNotBlank() || state.liveReasoning.isNotBlank() || state.liveTools.isNotEmpty() || state.liveCompacting)
    val density = LocalDensity.current
    val densityScale = density.density
    var composerHeightPx by remember { mutableStateOf(0) }
    val composerHeight = with(density) { composerHeightPx.toDp() }
    val isUserDragging by listState.interactionSource.collectIsDraggedAsState()
    var keepBottomAnchored by remember { mutableStateOf(true) }
    var isAtBottom by remember { mutableStateOf(true) }
    var userScrolledTowardBottom by remember { mutableStateOf(false) }
    val liveStreamMarkdownState = remember(state.currentSessionKey) { StreamingMarkdownState() }
    val scrollAnchorConnection = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput) {
                    if (available.y > 0f) {
                        // 用户手指下滑（向上翻阅长回复/历史）→ 立即解除跟底
                        keepBottomAnchored = false
                        userScrolledTowardBottom = false
                    } else if (available.y < 0f) {
                        userScrolledTowardBottom = true
                    }
                }
                return Offset.Zero
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.SideEffect) {
                    if (consumed.y > 0f) {
                        keepBottomAnchored = false
                        userScrolledTowardBottom = false
                    } else if (consumed.y < 0f) {
                        userScrolledTowardBottom = true
                    }
                }
                return Offset.Zero
            }
        }
    }

    LaunchedEffect(state.currentSessionKey) {
        previousLastMessageId = null
        keepBottomAnchored = true
        isAtBottom = true
        userScrolledTowardBottom = false
    }

    // 追踪用户手动上滑/回底：只有用户主动向下滚动到底部时才重新锚定，
    // 禁止因流式结束/布局收缩导致 nearBottom 短暂变 true 时静默重新跟底。
    LaunchedEffect(listState) {
        snapshotFlow {
            val layoutInfo = listState.layoutInfo
            val sentinel = layoutInfo.visibleItemsInfo.firstOrNull { it.key == OPENCLAW_BOTTOM_SENTINEL_KEY }
            val viewportEnd = layoutInfo.viewportEndOffset - layoutInfo.afterContentPadding
            val nearBottom = sentinel != null && (sentinel.offset + sentinel.size) <= viewportEnd + (12f * densityScale)
            Triple(isUserDragging, nearBottom, listState.isScrollInProgress)
        }
            .distinctUntilChanged()
            .collect { (dragging, nearBottom, scrolling) ->
                isAtBottom = nearBottom
                if (dragging) {
                    if (!nearBottom) {
                        keepBottomAnchored = false
                    } else if (userScrolledTowardBottom) {
                        keepBottomAnchored = true
                    }
                } else if (nearBottom && !keepBottomAnchored && userScrolledTowardBottom) {
                    keepBottomAnchored = true
                    userScrolledTowardBottom = false
                }
                if (!dragging && !scrolling) {
                    userScrolledTowardBottom = false
                }
            }
    }

    // 新消息到来或首次进入会话时定位到最底部哨兵；用户已上翻阅读（keepBottomAnchored == false）时绝不拉回底部。
    LaunchedEffect(lastMessageId) {
        val latest = lastMessageId ?: return@LaunchedEffect
        if (latest == previousLastMessageId) return@LaunchedEffect
        val isInitial = previousLastMessageId == null
        previousLastMessageId = latest
        if (isInitial || (keepBottomAnchored && !isUserDragging)) {
            keepBottomAnchored = true
            val total = listState.layoutInfo.totalItemsCount
            if (total > 0) {
                if (isInitial) {
                    listState.scrollToItem(total - 1)
                } else {
                    listState.animateScrollToItem(total - 1)
                }
            }
        }
    }

    // 复用主对话同款帧时钟平滑跟底：持续追踪底部哨兵相对输入框顶沿的溢出像素，
    // 不反复打断重启滚动动画，彻底避免文字掉到输入框下面或上滚卡顿。
    val shouldFollowBottom by rememberUpdatedState(
        keepBottomAnchored && !isUserDragging && (hasLivePreview || state.sending || state.running),
    )
    val bottomFollowDecisions = remember(listState) {
        Channel<BottomFollowDecision>(Channel.CONFLATED)
    }

    LaunchedEffect(listState) {
        snapshotFlow {
            val layoutInfo = listState.layoutInfo
            val bottomIndex = (layoutInfo.totalItemsCount - 1).coerceAtLeast(0)
            val sentinel = layoutInfo.visibleItemsInfo.firstOrNull { it.key == OPENCLAW_BOTTOM_SENTINEL_KEY }
            Triple(
                shouldFollowBottom,
                bottomIndex,
                Triple(
                    sentinel?.let { it.offset + it.size },
                    layoutInfo.viewportEndOffset - layoutInfo.afterContentPadding,
                    layoutInfo.visibleItemsInfo.lastOrNull()?.index,
                ),
            )
        }
            .distinctUntilChanged()
            .collect { (enabled, bottomIndex, metrics) ->
                val decision = resolveBottomFollowDecision(
                    enabled = enabled,
                    bottomItemIndex = bottomIndex,
                    sentinelBottom = metrics.first,
                    viewportEnd = metrics.second,
                    lastVisibleIndex = metrics.third,
                )
                bottomFollowDecisions.trySend(decision)
            }
    }

    LaunchedEffect(listState, bottomFollowDecisions) {
        var remainingDistancePx = 0f
        var requestIndex: Int? = null
        var previousFrameNanos = 0L

        fun accept(decision: BottomFollowDecision) {
            remainingDistancePx = decision.scrollByPx.toFloat()
            requestIndex = decision.requestIndex
        }

        while (currentCoroutineContext().isActive) {
            if (remainingDistancePx <= 0f && requestIndex == null) {
                accept(bottomFollowDecisions.receive())
                previousFrameNanos = 0L
            }
            while (true) {
                val latest = bottomFollowDecisions.tryReceive().getOrNull() ?: break
                accept(latest)
            }
            if (!shouldFollowBottom) {
                remainingDistancePx = 0f
                requestIndex = null
                continue
            }
            val targetIndex = requestIndex
            if (targetIndex != null) {
                listState.requestScrollToItem(targetIndex)
                requestIndex = null
                remainingDistancePx = 0f
                continue
            }
            if (remainingDistancePx <= 0f) continue

            val frameNanos = withFrameNanos { it }
            val elapsedSeconds = if (previousFrameNanos == 0L) {
                1f / 60f
            } else {
                ((frameNanos - previousFrameNanos) / 1_000_000_000f).coerceIn(0f, 0.05f)
            }
            previousFrameNanos = frameNanos

            while (true) {
                val latest = bottomFollowDecisions.tryReceive().getOrNull() ?: break
                accept(latest)
            }
            if (!shouldFollowBottom || requestIndex != null || remainingDistancePx <= 0f) continue

            val step = smoothBottomFollowStep(
                distancePx = remainingDistancePx,
                elapsedSeconds = elapsedSeconds,
                density = densityScale,
            )
            var consumedStep = 0f
            try {
                listState.scroll {
                    scrollBy(step)
                    consumedStep = step
                }
                remainingDistancePx = if (consumedStep > 0f) {
                    (remainingDistancePx - consumedStep).coerceAtLeast(0f)
                } else {
                    0f
                }
            } catch (cancelled: CancellationException) {
                if (!currentCoroutineContext().isActive) throw cancelled
                remainingDistancePx = 0f
            }
        }
    }
    val chatBackdrop = rememberGlassBackdrop()
    val speechSettings by remember { SpeechSettingsRepository.settingsFlow() }.collectAsStateWithLifecycle(initialValue = null)
    val recognitionEnabled = speechSettings?.recognitionEnabled == true
    val latestSending = rememberUpdatedState(state.sending)

    val searchQueryState = remember(state.currentSessionKey, searchOpen) { androidx.compose.foundation.text.input.TextFieldState() }
    val searchQuery = if (searchOpen) searchQueryState.text.toString().trim() else ""
    val headerItemCount =
        (if (state.currentSessionKey == null) 1 else 0) +
            (if (state.hasMoreHistory || state.isLoadingMoreHistory) 1 else 0)
    val matchIndices = remember(searchQuery, state.messages) {
        if (searchQuery.isBlank()) {
            emptyList()
        } else {
            state.messages.mapIndexedNotNull { idx, msg ->
                val hit = msg.text.contains(searchQuery, ignoreCase = true) ||
                    msg.reasoning?.contains(searchQuery, ignoreCase = true) == true ||
                    msg.mediaName?.contains(searchQuery, ignoreCase = true) == true ||
                    msg.resolvedAttachments().any { it.name.contains(searchQuery, ignoreCase = true) }
                if (hit) idx else null
            }
        }
    }
    var activeMatchSlot by remember(searchQuery, state.currentSessionKey) { mutableIntStateOf(matchIndices.lastIndex.coerceAtLeast(0)) }
    val activeMatchedMessageId = if (matchIndices.isNotEmpty()) {
        state.messages.getOrNull(matchIndices[activeMatchSlot.coerceIn(0, matchIndices.lastIndex)])?.id
    } else {
        null
    }
    LaunchedEffect(searchOpen, searchQuery, activeMatchSlot, matchIndices.size) {
        if (!searchOpen || matchIndices.isEmpty()) return@LaunchedEffect
        val msgIndex = matchIndices[activeMatchSlot.coerceIn(0, matchIndices.lastIndex)]
        keepBottomAnchored = false
        listState.animateScrollToItem(headerItemCount + msgIndex)
    }

    fun submitTextAndAttachment(text: String) {
        val body = text.trim()
        val attachments = latestPendingAttachments.value
        if (attachments.isNotEmpty()) {
            val uploadItems = attachments.map {
                OpenClawUploadItem(
                    name = it.name,
                    mime = it.mime,
                    bytes = it.bytes,
                    localPath = it.localPath,
                )
            }
            if (store.uploadFiles(uploadItems, body)) {
                keepBottomAnchored = true
                pendingAttachments = emptyList()
                draft.clearText()
            }
        } else if (body.isNotEmpty()) {
            keepBottomAnchored = true
            store.send(body)
            draft.clearText()
        }
    }

    val dictation = rememberSpeechInput(
        onHoldResult = { recognized ->
            val spoken = recognized.trim()
            if (spoken.isEmpty() || currentSession.value == null || latestSending.value) {
                return@rememberSpeechInput
            }
            val currentDraft = draft.text.toString()
            val toSubmit = if (currentDraft.isBlank()) {
                spoken
            } else {
                draft.edit {
                    val range = selection
                    replace(range.min, range.max, spoken)
                    selection = TextRange(range.min + spoken.length)
                }
                draft.text.toString().trim()
            }
            submitTextAndAttachment(toSubmit)
        },
        onResult = { recognized ->
            if (currentSession.value == null) return@rememberSpeechInput
            draft.edit {
                val range = selection
                replace(range.min, range.max, recognized)
                selection = TextRange(range.min + recognized.length)
            }
        },
    )
    val dictationState by dictation.state.collectAsStateWithLifecycle()
    var holdCancelling by remember { mutableStateOf(false) }
    val isHoldingSpeech =
        dictationState.active && dictationState.holdToTalk &&
            dictationState.phase != EtaSpeechPhase.RECOGNIZING
    LaunchedEffect(isHoldingSpeech) {
        if (!isHoldingSpeech) holdCancelling = false
    }
    LaunchedEffect(state.currentSessionKey, recognitionEnabled) {
        dictation.cancel()
    }

    SpeechPlaybackHost {
    var inputContainerTopPx by remember { mutableFloatStateOf(0f) }
    var showAttachPopup by remember { mutableStateOf(false) }
    val attachPopupAnchor = rememberGlassPopupAnchor()
    var attachButtonTopPx by remember { mutableFloatStateOf(0f) }
    var attachButtonBottomPx by remember { mutableFloatStateOf(0f) }
    var measuredAttachPopupHeightPx by remember { mutableFloatStateOf(0f) }
    Box(modifier = modifier.fillMaxSize().clipToBounds()) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .captureGlassBackdrop(chatBackdrop)
                .nestedScroll(scrollAnchorConnection),
            contentPadding = PaddingValues(
                top = topInset + if (searchOpen) 62.dp else 10.dp,
                bottom = composerHeight + 24.dp,
            ),
            verticalArrangement = Arrangement.Top,
        ) {
            if (state.currentSessionKey == null) {
                item {
                    Text(
                        text = "点击顶栏选择会话，或新建会话",
                        fontSize = 13.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 12.dp),
                        textAlign = TextAlign.Center,
                    )
                }
            }
            if (state.hasMoreHistory || state.isLoadingMoreHistory) {
                item(key = "load-earlier") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !state.isLoadingMoreHistory) {
                                store.loadMoreHistory()
                            }
                            .padding(vertical = 10.dp),
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        Text(
                            text = if (state.isLoadingMoreHistory) {
                                "正在加载更早的消息…"
                            } else {
                                "加载更早的消息"
                            },
                            fontSize = 12.sp,
                            color = MiuixTheme.colorScheme.primary,
                        )
                    }
                }
            }
            itemsIndexed(state.messages, key = { _, message -> message.id }) { index, message ->
                val previous = state.messages.getOrNull(index - 1)
                val showTime = previous == null || message.timestamp - previous.timestamp > 5 * 60_000L
                val isSearchMatch = message.id == activeMatchedMessageId
                Column(modifier = Modifier.fillMaxWidth()) {
                    if (showTime) {
                        Text(
                            text = formatMessageTime(message.timestamp),
                            fontSize = 11.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            textAlign = TextAlign.Center,
                        )
                    }
                    ChatBubble(
                        message = message,
                        mediaClient = store.mediaClient(),
                        configProvider = store::config,
                        onRetry = { store.retryMessage(message.id) },
                        highlighted = isSearchMatch,
                        retainedStreamingState = if (index == state.messages.lastIndex) liveStreamMarkdownState else null,
                    )
                }
            }
            if (hasLivePreview) {
                item(key = "live-streaming-bubble") {
                    ChatBubble(
                        message = OpenClawMessage(
                            id = state.liveRunId ?: "live",
                            conversationId = state.currentSessionKey.orEmpty(),
                            role = OpenClawMessage.Role.ASSISTANT,
                            text = state.liveText,
                            timestamp = System.currentTimeMillis(),
                            reasoning = state.liveReasoning.takeIf { it.isNotBlank() },
                            tools = state.liveTools,
                            streaming = true,
                        ),
                        mediaClient = store.mediaClient(),
                        configProvider = store::config,
                        onRetry = {},
                        compacting = state.liveCompacting,
                        retainedStreamingState = liveStreamMarkdownState,
                    )
                }
            }
            item(key = OPENCLAW_BOTTOM_SENTINEL_KEY) {
                Spacer(Modifier.height(1.dp))
            }
        }

        AnimatedVisibility(
            visible = searchOpen,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = topInset + 6.dp, start = 14.dp, end = 14.dp),
            enter = fadeIn(tween(150)) + expandVertically(expandFrom = Alignment.Top),
            exit = fadeOut(tween(110)) + shrinkVertically(shrinkTowards = Alignment.Top),
        ) {
            OpenClawSearchBar(
                queryState = searchQueryState,
                matchCount = matchIndices.size,
                currentMatchIndex = if (matchIndices.isEmpty()) 0 else activeMatchSlot + 1,
                onPrev = {
                    if (matchIndices.isNotEmpty()) {
                        activeMatchSlot = if (activeMatchSlot <= 0) matchIndices.lastIndex else activeMatchSlot - 1
                    }
                },
                onNext = {
                    if (matchIndices.isNotEmpty()) {
                        activeMatchSlot = if (activeMatchSlot >= matchIndices.lastIndex) 0 else activeMatchSlot + 1
                    }
                },
                onClose = {
                    searchQueryState.clearText()
                    onCloseSearch()
                },
            )
        }

        AnimatedVisibility(
            visible = !keepBottomAnchored && !isAtBottom,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = composerHeight + 12.dp),
            enter = fadeIn(tween(160)) + scaleIn(tween(180), initialScale = 0.82f),
            exit = fadeOut(tween(100)) + scaleOut(tween(120), targetScale = 0.86f),
        ) {
            GlassIconButton(
                onClick = {
                    keepBottomAnchored = true
                    uploadScope.launch {
                        val bottomIndex = (listState.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)
                        listState.animateScrollToItem(bottomIndex)
                    }
                },
                backdrop = chatBackdrop,
                size = 40.dp,
            ) {
                Icon(
                    painter = rememberSymbolPainter(MiuixIcons.Symbol.ArrowDown),
                    contentDescription = stringResource(R.string.ui_back_to_bottom_32282e),
                    modifier = Modifier.size(18.dp),
                    tint = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.85f),
                )
            }
        }

        val surface = MiuixTheme.colorScheme.surface
        Column(
            modifier = Modifier.align(Alignment.BottomCenter)
                .fillMaxWidth()
                .onSizeChanged { composerHeightPx = it.height }
                .imePadding()
                .background(
                    Brush.verticalGradient(
                        0.0f to Color.Transparent,
                        0.26f to surface.copy(alpha = 0.86f),
                        0.55f to surface.copy(alpha = 0.98f),
                        1.0f to surface,
                    ),
                )
                .navigationBarsPadding(),
        ) {
            if (state.currentSessionDeleted) {
                NoticeLine("该会话已在 OpenClaw 中被删除，请从顶栏选择其他会话")
            }
            state.error?.let { NoticeLine(it) }
            val bannerText = when {
                state.isCompacting -> "正在压缩上下文…"
                state.isResetting -> "正在重置当前会话…"
                state.liveCompacting -> "OpenClaw 正在自动压缩上下文…"
                else -> state.statusBanner
            }
            if (bannerText != null) {
                OpenClawStatusBanner(
                    text = bannerText,
                    dismissible = !state.isCompacting && !state.isResetting && !state.liveCompacting,
                    onDismiss = { store.dismissStatusBanner() },
                )
            }
            val activity = when {
                state.sending -> "发送中…"
                state.isRunActive -> {
                    val agentName = state.agents.firstOrNull { it.id == state.currentAgentId }?.name
                        ?.takeIf { it.isNotBlank() }
                        ?: state.currentAgentId.ifBlank { "OpenClaw" }
                    "$agentName 回复中…"
                }
                state.isLoadingHistory -> "正在加载历史…"
                else -> null
            }
            if (activity != null) {
                // 与主对话一致的扫光：主色高光缓慢掠过文字
                io.github.mangi.eta.ui.components.chat.ShimmerText(
                    text = activity,
                    active = state.sending || state.isRunActive,
                    style = MiuixTheme.textStyles.body2.copy(fontSize = 11.sp),
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 2.dp),
                )
            }

            // 与模型对话 AgentChatInputBar 完全同构的双层玻璃输入栏 + 思考强度 + 语音听写 + 上下文用量圆环 + 停止按钮 + / 斜杠指令补全。
            val enabled = state.currentSessionKey != null
            val draftText = draft.text.toString()
            val showSlashSheet = enabled && !state.sending &&
                draftText.startsWith("/") && !draftText.contains("\n") && !draftText.contains(" ")
            LaunchedEffect(showSlashSheet) {
                if (showSlashSheet && state.commands.isEmpty() && !state.isLoadingCommands) {
                    store.loadCommands(force = true)
                }
            }
            val canSend = enabled && !state.sending && !readingAttachment &&
                (draft.text.isNotBlank() || pendingAttachments.isNotEmpty())
            val showStopButton = enabled && state.isRunActive && !canSend
            val isDark = MiuixTheme.colorScheme.surface.luminance() < 0.5f
            val ink = MiuixTheme.colorScheme.onSurface.copy(alpha = 1f)
            val inputTextStyle = MiuixTheme.textStyles.body1.copy(
                lineHeight = 22.sp,
                lineHeightStyle = EditorialLineHeightStyle,
            )

            if (showSlashSheet) {
                OpenClawSlashCommandSheet(
                    query = draftText,
                    commands = state.commands,
                    onPick = { cmd ->
                        when (cmd.command.lowercase()) {
                            "/compact" -> {
                                draft.clearText()
                                store.compactSession()
                            }
                            "/new", "/reset" -> {
                                draft.clearText()
                                store.resetSession()
                            }
                            "/stop" -> {
                                draft.clearText()
                                store.abortRun()
                            }
                            else -> if (cmd.acceptsArgs) {
                                val next = "${cmd.command} "
                                draft.edit {
                                    replace(0, length, next)
                                    selection = TextRange(next.length)
                                }
                            } else {
                                submitTextAndAttachment(cmd.command)
                            }
                        }
                    },
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 14.dp, start = 14.dp, end = 14.dp, bottom = 10.dp),
            ) {
                if (recognitionEnabled) {
                    SpeechInputFeedback(dictation, holdCancelling = holdCancelling)
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .onGloballyPositioned { coords ->
                            inputContainerTopPx = coords.boundsInWindow().top
                        }
                        .openClawInputSurface(
                            glassBackdrop = chatBackdrop,
                            isHoldingSpeech = isHoldingSpeech,
                            holdCancelling = holdCancelling,
                        )
                        .animateContentSize(animationSpec = tween(220, easing = FastOutSlowInEasing))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                ) {
                    if (readingAttachment) {
                        Text(
                            text = "正在读取附件…",
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 6.dp),
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                    if (pendingAttachments.isNotEmpty()) {
                        LazyRow(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 6.dp, end = 6.dp, bottom = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            items(pendingAttachments, key = { it.id }) { attachment ->
                                if (attachment.previewBitmap != null) {
                                    Box(modifier = Modifier.size(60.dp)) {
                                        Image(
                                            bitmap = attachment.previewBitmap,
                                            contentDescription = attachment.name,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .clip(RoundedCornerShape(12.dp)),
                                        )
                                        Box(
                                            modifier = Modifier
                                                .align(Alignment.TopEnd)
                                                .padding(3.dp)
                                                .size(18.dp)
                                                .clip(CircleShape)
                                                .background(Color.Black.copy(alpha = 0.62f))
                                                .clickable(enabled = !state.sending) {
                                                    pendingAttachments = pendingAttachments.filterNot { it.id == attachment.id }
                                                },
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Icon(
                                                painter = rememberSymbolPainter(MiuixIcons.Symbol.Close1),
                                                contentDescription = "移除附件",
                                                modifier = Modifier.size(12.dp),
                                                tint = Color.White,
                                            )
                                        }
                                    }
                                } else {
                                    Row(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(MiuixTheme.colorScheme.surface)
                                            .padding(start = 8.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Icon(
                                            painter = rememberSymbolPainter(MiuixIcons.Symbol.File),
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp),
                                            tint = MiuixTheme.colorScheme.primary,
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            text = attachment.name,
                                            modifier = Modifier.widthIn(max = 156.dp),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            style = MiuixTheme.textStyles.body2,
                                            color = MiuixTheme.colorScheme.onSurface,
                                        )
                                        IconButton(
                                            onClick = {
                                                pendingAttachments = pendingAttachments.filterNot { it.id == attachment.id }
                                            },
                                            enabled = !state.sending,
                                            minWidth = 26.dp,
                                            minHeight = 26.dp,
                                        ) {
                                            Icon(
                                                painter = rememberSymbolPainter(MiuixIcons.Symbol.Close1),
                                                contentDescription = "移除附件",
                                                modifier = Modifier.size(14.dp),
                                                tint = MiuixTheme.colorScheme.onSurfaceVariantActions,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 36.dp)
                            .padding(horizontal = 6.dp, vertical = 5.dp),
                        contentAlignment = Alignment.TopStart,
                    ) {
                        if (draft.text.isBlank()) {
                            val hintColor by animateColorAsState(
                                targetValue = when {
                                    isHoldingSpeech && holdCancelling -> StatusError
                                    isHoldingSpeech -> MiuixTheme.colorScheme.primary
                                    else -> MiuixTheme.colorScheme.onSurfaceVariantSummary
                                },
                                animationSpec = tween(durationMillis = 150),
                                label = "openclaw_input_hint_color",
                            )
                            Text(
                                text = when {
                                    isHoldingSpeech && holdCancelling ->
                                        stringResource(R.string.speech_hold_release_to_cancel)
                                    isHoldingSpeech -> stringResource(R.string.voice_release_to_send)
                                    !enabled -> "先选择会话"
                                    else -> "发消息给 OpenClaw…"
                                },
                                style = inputTextStyle,
                                color = hintColor,
                                maxLines = 1,
                            )
                        }
                        BasicTextField(
                            state = draft,
                            enabled = enabled && !state.sending,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Default),
                            textStyle = inputTextStyle.copy(color = MiuixTheme.colorScheme.onSurface),
                            cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
                            lineLimits = TextFieldLineLimits.MultiLine(
                                minHeightInLines = 1,
                                maxHeightInLines = 6,
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val attachPopupLayout = rememberInputBarPopupLayout(
                            inputContainerTopPx = inputContainerTopPx,
                            anchorTopPx = attachButtonTopPx,
                            anchorBottomPx = attachButtonBottomPx,
                            measuredHeightPx = measuredAttachPopupHeightPx,
                        )
                        val overlayBackdrop = currentGlassOverlayBackdrop() ?: LocalGlassPageBackdrop.current ?: chatBackdrop
                        Box {
                            IconButton(
                                onClick = { showAttachPopup = true },
                                enabled = enabled && !state.sending && !readingAttachment,
                                minWidth = 34.dp,
                                minHeight = 34.dp,
                                modifier = Modifier
                                    .glassPopupAnchor(
                                        anchor = attachPopupAnchor,
                                        cornerRadius = 17.dp,
                                    )
                                    .onGloballyPositioned { coords ->
                                        val bounds = coords.boundsInWindow()
                                        attachButtonTopPx = bounds.top
                                        attachButtonBottomPx = bounds.bottom
                                    },
                            ) {
                                Icon(
                                    painter = rememberSymbolPainter(MiuixIcons.Symbol.Add),
                                    contentDescription = "添加附件",
                                    modifier = Modifier
                                        .size(23.dp)
                                        .glassPopupAnchorContent(attachPopupAnchor),
                                    tint = if (enabled) {
                                        MiuixTheme.colorScheme.onSurface.copy(alpha = 0.72f)
                                    } else {
                                        MiuixTheme.colorScheme.disabledOnSurface
                                    },
                                )
                            }
                            TopLayer {
                                GlassTransformPopup(
                                    show = showAttachPopup,
                                    onDismissRequest = { showAttachPopup = false },
                                    anchor = attachPopupAnchor,
                                    backdrop = overlayBackdrop,
                                    gap = attachPopupLayout.gap,
                                    sizing = GlassPopupSizing(maxHeight = attachPopupLayout.maxHeight),
                                    onMeasured = { measuredAttachPopupHeightPx = it.height },
                                    anchorContent = {
                                        Icon(
                                            painter = rememberSymbolPainter(MiuixIcons.Symbol.Add),
                                            contentDescription = null,
                                            modifier = Modifier.size(23.dp),
                                            tint = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.72f),
                                        )
                                    },
                                ) {
                                    GlassPopupItem(
                                        text = "相册选图",
                                        icon = rememberSymbolVector(MiuixIcons.Symbol.Image),
                                        onClick = {
                                            showAttachPopup = false
                                            pickerSession = state.currentSessionKey
                                            photoPicker.launch(
                                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                                            )
                                        },
                                    )
                                    GlassPopupItem(
                                        text = "拍照",
                                        icon = rememberSymbolVector(MiuixIcons.Symbol.TakePhoto),
                                        onClick = {
                                            showAttachPopup = false
                                            val sessionKey = state.currentSessionKey ?: return@GlassPopupItem
                                            runCatching {
                                                val dir = File(context.cacheDir, "openclaw_media").apply { mkdirs() }
                                                val file = File(dir, "capture-${System.currentTimeMillis()}.jpg")
                                                val uri = FileProvider.getUriForFile(
                                                    context,
                                                    "${context.packageName}.fileprovider",
                                                    file,
                                                )
                                                pendingCameraCapture = sessionKey to file
                                                cameraLauncher.launch(uri)
                                            }.onFailure {
                                                pendingCameraCapture = null
                                                Toast.makeText(context, "无法启动相机", Toast.LENGTH_SHORT).show()
                                            }
                                        },
                                    )
                                    GlassPopupItem(
                                        text = "选择文件",
                                        icon = rememberSymbolVector(MiuixIcons.Symbol.File),
                                        onClick = {
                                            showAttachPopup = false
                                            pickerSession = state.currentSessionKey
                                            filePicker.launch(arrayOf("*/*"))
                                        },
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.width(4.dp))

                        OpenClawThinkingChip(
                            currentLevel = state.activeThinkingLevel,
                            enabled = enabled && !state.sending,
                            switching = state.isSwitchingThinking,
                            onSelect = { level -> store.selectThinkingLevel(level) },
                        )

                        Spacer(modifier = Modifier.weight(1f))

                        state.activeContextUsage?.let { usage ->
                            AgentContextUsageButton(
                                usage = usage.toUi(),
                                canCompact = !state.isCompacting && !state.isRunActive,
                                onCompact = { store.compactSession() },
                            )
                            Spacer(modifier = Modifier.width(2.dp))
                        }

                        if (recognitionEnabled) {
                            SpeechDictationButton(
                                controller = dictation,
                                enabled = enabled && !state.sending,
                                holdCancelling = holdCancelling,
                                onHoldCancellingChange = { holdCancelling = it },
                            )
                            Spacer(modifier = Modifier.width(2.dp))
                        }

                        val sendButtonColor by animateColorAsState(
                            targetValue = when {
                                showStopButton -> MiuixTheme.colorScheme.onSurface
                                state.sending -> MiuixTheme.colorScheme.onSurface
                                canSend -> MiuixTheme.colorScheme.primary
                                else -> ink.copy(alpha = if (isDark) 0.08f else 0.06f)
                            },
                            animationSpec = tween(durationMillis = 160),
                            label = "openclaw_send_button_color",
                        )
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .clickable(
                                    enabled = if (showStopButton) !state.isAborting else canSend,
                                    onClick = {
                                        if (showStopButton) {
                                            store.abortRun()
                                        } else {
                                            dictation.cancel()
                                            submitTextAndAttachment(draft.text.toString())
                                        }
                                    },
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(32.dp)
                                    .clip(CircleShape)
                                    .background(sendButtonColor),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    painter = rememberSymbolPainter(if (showStopButton) MiuixIcons.Symbol.Close1 else MiuixIcons.Symbol.Send),
                                    contentDescription = if (showStopButton) "停止生成" else "发送",
                                    modifier = Modifier.size(16.dp),
                                    tint = when {
                                        showStopButton -> MiuixTheme.colorScheme.surface
                                        canSend -> MiuixTheme.colorScheme.onPrimary
                                        else -> MiuixTheme.colorScheme.onSurfaceVariantActions
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    }
}

/**
 * 用户发出的附件区：与模型对话保持一致，独立右对齐排布在文字气泡上方。
 * 图片以紧凑圆角图组/原图比例卡片展示并支持全屏缩放预览，非图片文件以可点击卡片展示并支持直接打开。
 */
@Composable
private fun OpenClawUserAttachments(
    messageId: String,
    attachments: List<OpenClawAttachment>,
    client: OpenClawApi,
    configProvider: () -> OpenClawConfig,
    highlightBorder: Boolean,
    highlightColor: Color,
) {
    val imageAttachments = remember(attachments) {
        attachments.filter { it.mime.startsWith("image/", ignoreCase = true) || OpenClawMedia.isImage(it.name) }
    }
    val fileAttachments = remember(attachments) {
        attachments.filterNot { it.mime.startsWith("image/", ignoreCase = true) || OpenClawMedia.isImage(it.name) }
    }
    Column(
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (imageAttachments.isNotEmpty()) {
            OpenClawUserImageGrid(
                messageId = messageId,
                attachments = imageAttachments,
                client = client,
                configProvider = configProvider,
                highlightBorder = highlightBorder && fileAttachments.isEmpty(),
                highlightColor = highlightColor,
            )
        }
        fileAttachments.forEachIndexed { idx, attachment ->
            OpenClawUserFileCard(
                key = "$messageId-file-$idx-${attachment.name}",
                attachment = attachment,
                client = client,
                configProvider = configProvider,
                highlightBorder = highlightBorder,
                highlightColor = highlightColor,
            )
        }
    }
}

@Composable
private fun OpenClawUserImageGrid(
    messageId: String,
    attachments: List<OpenClawAttachment>,
    client: OpenClawApi,
    configProvider: () -> OpenClawConfig,
    highlightBorder: Boolean,
    highlightColor: Color,
) {
    val context = LocalContext.current
    val previewer = LocalChatImagePreviewer.current
    val outlineColor = MiuixTheme.colorScheme.outline.copy(alpha = 0.55f)
    val borderWidth = if (highlightBorder) 1.dp else 0.5.dp
    val borderColor = if (highlightBorder) highlightColor else outlineColor
    val single = attachments.size == 1
    val cornerRadius = if (single) 16.dp else 14.dp
    val itemBounds = remember(messageId) { HashMap<Int, Rect>() }

    var resolvedFiles by remember(messageId, attachments) {
        mutableStateOf<List<File?>>(
            attachments.map { att -> att.localPath?.let(::File)?.takeIf { it.exists() && it.length() > 0L } },
        )
    }
    var bitmaps by remember(messageId, attachments) {
        mutableStateOf<List<ImageBitmap?>>(List(attachments.size) { null })
    }
    var settled by remember(messageId, attachments) { mutableStateOf(false) }

    LaunchedEffect(messageId, attachments) {
        settled = false
        val files = MutableList<File?>(attachments.size) { null }
        val decoded = MutableList<ImageBitmap?>(attachments.size) { null }
        attachments.forEachIndexed { index, att ->
            val existing = att.localPath?.let(::File)?.takeIf { it.exists() && it.length() > 0L }
            val file = existing ?: att.mediaUrl?.takeIf { it.isNotBlank() }?.let { url ->
                OpenClawMedia.downloadWithRetry(context, client, configProvider(), url, att.name).getOrNull()
            }
            files[index] = file
            if (file != null) {
                decoded[index] = withContext(Dispatchers.IO) {
                    OpenClawMedia.decodeBitmap(file, maxDimension = 1080)?.asImageBitmap()
                }
            }
        }
        resolvedFiles = files
        bitmaps = decoded
        settled = true
    }

    fun openPreview(clickedIndex: Int) {
        val entries = resolvedFiles.mapIndexedNotNull { idx, file ->
            file?.takeIf { it.exists() }?.let { idx to it.absolutePath }
        }
        val mappedIdx = entries.indexOfFirst { it.first == clickedIndex }
        if (mappedIdx >= 0 && previewer != null) {
            previewer.open(
                images = entries.map { it.second },
                initialIndex = mappedIdx,
                groupKey = messageId,
                sourceBoundsProvider = { pagerIdx ->
                    val origIdx = entries.getOrNull(pagerIdx)?.first
                    origIdx?.let { itemBounds[it] }
                },
                sourceCornerRadius = cornerRadius,
            )
            return
        }
        val fallbackFile = resolvedFiles.getOrNull(clickedIndex)
        if (fallbackFile != null && fallbackFile.exists()) {
            val att = attachments[clickedIndex]
            val mime = att.mime.ifBlank { OpenClawMedia.mimeOf(att.name) }
            if (!OpenClawMedia.open(context, fallbackFile, mime)) {
                Toast.makeText(context, "没有可打开此文件的应用", Toast.LENGTH_SHORT).show()
            }
        } else {
            Toast.makeText(context, "本地图片缓存已清理", Toast.LENGTH_SHORT).show()
        }
    }

    if (single) {
        val bitmap = bitmaps.firstOrNull()
        if (bitmap == null && settled) {
            OpenClawUserFileCard(
                key = "$messageId-img-fallback-0",
                attachment = attachments[0],
                client = client,
                configProvider = configProvider,
                highlightBorder = highlightBorder,
                highlightColor = highlightColor,
            )
            return
        }
        val (cardW, cardH) = if (bitmap != null) {
            val rawRatio = bitmap.width.toFloat() / bitmap.height.toFloat().coerceAtLeast(1f)
            val ratio = rawRatio.coerceIn(0.54f, 1.85f)
            val maxW = if (ratio > 1.15f) 204.dp else 176.dp
            val maxH = 216.dp
            if (maxW / ratio <= maxH) maxW to (maxW / ratio) else (maxH * ratio) to maxH
        } else {
            160.dp to 160.dp
        }
        OpenClawUserImageCard(
            bitmap = bitmap,
            contentDescription = attachments[0].name,
            width = cardW,
            height = cardH,
            cornerRadius = cornerRadius,
            borderWidth = borderWidth,
            borderColor = borderColor,
            isHiddenInViewer = { previewer?.isPresenting(messageId, 0) == true },
            onBoundsChanged = { itemBounds[0] = it },
            onClick = { openPreview(0) },
        )
        return
    }

    val twoUp = attachments.size == 2
    val cardW = if (twoUp) 118.dp else 98.dp
    val cardH = if (twoUp) 148.dp else 124.dp
    val rowModifier = if (attachments.size > 2) {
        Modifier
            .widthIn(max = 316.dp)
            .horizontalScroll(rememberScrollState())
    } else {
        Modifier
    }
    Row(
        modifier = rowModifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        attachments.forEachIndexed { index, attachment ->
            OpenClawUserImageCard(
                bitmap = bitmaps.getOrNull(index),
                contentDescription = attachment.name,
                width = cardW,
                height = cardH,
                cornerRadius = cornerRadius,
                borderWidth = borderWidth,
                borderColor = borderColor,
                isHiddenInViewer = { previewer?.isPresenting(messageId, index) == true },
                onBoundsChanged = { itemBounds[index] = it },
                onClick = { openPreview(index) },
            )
        }
    }
}

@Composable
private fun OpenClawUserImageCard(
    bitmap: ImageBitmap?,
    contentDescription: String,
    width: Dp,
    height: Dp,
    cornerRadius: Dp,
    borderWidth: Dp,
    borderColor: Color,
    isHiddenInViewer: () -> Boolean,
    onBoundsChanged: (Rect) -> Unit,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(width = width, height = height)
            .onGloballyPositioned { coords ->
                if (coords.isAttached) onBoundsChanged(coords.boundsInWindow())
            }
            .graphicsLayer {
                alpha = if (isHiddenInViewer()) 0f else 1f
            }
            .squircleSurface(
                color = MiuixTheme.colorScheme.surfaceContainer,
                cornerRadius = cornerRadius,
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                modifier = Modifier.matchParentSize(),
            )
        } else {
            Icon(
                painter = rememberSymbolPainter(MiuixIcons.Symbol.File),
                contentDescription = contentDescription,
                tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.size(22.dp),
            )
        }
        Box(
            modifier = Modifier
                .matchParentSize()
                .squircleBorder(width = borderWidth, color = borderColor, cornerRadius = cornerRadius),
        )
    }
}

@Composable
private fun OpenClawUserFileCard(
    key: String,
    attachment: OpenClawAttachment,
    client: OpenClawApi,
    configProvider: () -> OpenClawConfig,
    highlightBorder: Boolean,
    highlightColor: Color,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val name = attachment.name.ifBlank { OpenClawMedia.displayName(attachment.mediaUrl, null) }
    val mime = attachment.mime.ifBlank { OpenClawMedia.mimeOf(name) }
    var localFile by remember(key) {
        mutableStateOf(attachment.localPath?.let(::File)?.takeIf { it.exists() && it.length() > 0L })
    }
    var loading by remember(key) { mutableStateOf(false) }
    val borderColor = if (highlightBorder) highlightColor else MiuixTheme.colorScheme.outline.copy(alpha = 0.5f)
    val borderWidth = if (highlightBorder) 1.dp else 0.5.dp
    val cornerRadius = 14.dp

    fun openAttachment() {
        val existing = localFile?.takeIf { it.exists() && it.length() > 0L }
        if (existing != null) {
            if (!OpenClawMedia.open(context, existing, mime)) {
                Toast.makeText(context, "没有可打开此文件的应用", Toast.LENGTH_SHORT).show()
            }
            return
        }
        val remoteUrl = attachment.mediaUrl?.takeIf { it.isNotBlank() }
        if (remoteUrl == null) {
            Toast.makeText(context, "本地文件缓存已清理，无法打开", Toast.LENGTH_SHORT).show()
            return
        }
        if (loading) return
        loading = true
        scope.launch {
            try {
                OpenClawMedia.downloadWithRetry(context, client, configProvider(), remoteUrl, name).fold(
                    onSuccess = { downloaded ->
                        localFile = downloaded
                        if (!OpenClawMedia.open(context, downloaded, mime)) {
                            Toast.makeText(context, "已下载，但没有可打开此文件的应用", Toast.LENGTH_SHORT).show()
                        }
                    },
                    onFailure = { failure ->
                        Toast.makeText(context, failure.message ?: "下载失败", Toast.LENGTH_SHORT).show()
                    },
                )
            } finally {
                loading = false
            }
        }
    }

    val canOpen = localFile != null || !attachment.mediaUrl.isNullOrBlank()
    Row(
        modifier = Modifier
            .widthIn(max = 280.dp)
            .squircleSurface(
                color = MiuixTheme.colorScheme.surfaceContainer,
                cornerRadius = cornerRadius,
            )
            .squircleBorder(
                width = borderWidth,
                color = borderColor,
                cornerRadius = cornerRadius,
            )
            .clickable(onClick = ::openAttachment)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painter = rememberSymbolPainter(MiuixIcons.Symbol.File),
            contentDescription = null,
            tint = MiuixTheme.colorScheme.primary,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(8.dp))
        Column(modifier = Modifier.weight(1f, fill = false)) {
            Text(
                text = name,
                fontSize = 13.sp,
                color = MiuixTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = when {
                    loading -> "正在加载…"
                    canOpen -> "点击打开"
                    else -> "本地缓存已清理"
                },
                fontSize = 11.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun MediaAttachment(
    message: OpenClawMessage,
    client: OpenClawApi,
    configProvider: () -> OpenClawConfig,
) {
    val context = LocalContext.current
    val imagePreviewer = LocalChatImagePreviewer.current
    val scope = rememberCoroutineScope()
    val name = OpenClawMedia.displayName(message.mediaUrl, message.mediaName)
    val mime = OpenClawMedia.mimeOf(name)
    val isImage = OpenClawMedia.isImage(name)
    var bitmap by remember(message.id) { mutableStateOf<ImageBitmap?>(null) }
    var loading by remember(message.id) { mutableStateOf(isImage) }
    var failed by remember(message.id) { mutableStateOf(false) }
    var localFile by remember(message.id) { mutableStateOf<File?>(null) }
    var transferring by remember(message.id) { mutableStateOf(false) }

    fun toast(text: String) {
        Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
    }

    suspend fun ensureDownloaded(): File? {
        localFile?.takeIf { it.exists() }?.let { return it }
        val src = message.mediaUrl ?: return null
        return OpenClawMedia.downloadWithRetry(context, client, configProvider(), src, name).fold(
            onSuccess = { file ->
                localFile = file
                file
            },
            onFailure = { failure ->
                toast(failure.message ?: "下载失败")
                null
            },
        )
    }

    fun openFile() {
        val cached = localFile
        if (cached != null) {
            if (!OpenClawMedia.open(context, cached, mime)) toast("没有可打开此文件的应用")
            return
        }
        if (transferring) return
        transferring = true
        scope.launch {
            try {
                val file = ensureDownloaded() ?: return@launch
                if (!OpenClawMedia.open(context, file, mime)) {
                    toast("已下载，但没有可打开此文件的应用")
                }
            } finally {
                transferring = false
            }
        }
    }

    fun saveToDevice() {
        if (transferring) return
        transferring = true
        scope.launch {
            try {
                val file = ensureDownloaded() ?: return@launch
                OpenClawMedia.saveToDevice(context, file, name, mime).fold(
                    onSuccess = { folder -> toast("已保存到 $folder") },
                    onFailure = { err -> toast(err.message ?: "保存失败") },
                )
            } finally {
                transferring = false
            }
        }
    }

    fun shareFile() {
        if (transferring) return
        transferring = true
        scope.launch {
            try {
                val file = ensureDownloaded() ?: return@launch
                if (!OpenClawMedia.share(context, file, mime, name)) {
                    toast("没有可分享此文件的应用")
                }
            } finally {
                transferring = false
            }
        }
    }

    LaunchedEffect(message.mediaUrl, isImage) {
        val src = message.mediaUrl ?: return@LaunchedEffect
        if (!isImage) return@LaunchedEffect
        loading = true
        OpenClawMedia.downloadWithRetry(context, client, configProvider(), src, name).fold(
            onSuccess = { file ->
                localFile = file
                val decoded = withContext(Dispatchers.IO) {
                    OpenClawMedia.decodeBitmap(file)?.asImageBitmap()
                }
                bitmap = decoded
                failed = decoded == null
                loading = false
            },
            onFailure = {
                failed = true
                loading = false
            },
        )
    }

    when {
        isImage && bitmap != null -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Image(
                bitmap = bitmap!!,
                contentDescription = name,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .heightIn(max = 220.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable {
                        val cached = localFile
                        if (cached != null && imagePreviewer != null) {
                            imagePreviewer.open(
                                images = listOf(cached.absolutePath),
                                initialIndex = 0,
                                sourceCornerRadius = 12.dp,
                            )
                        } else {
                            openFile()
                        }
                    },
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AnswerActionButton(
                    icon = MiuixIcons.Symbol.Download,
                    contentDescription = "保存到相册",
                    enabled = !transferring,
                    onClick = { saveToDevice() },
                )
                AnswerActionButton(
                    icon = MiuixIcons.Symbol.Share,
                    contentDescription = "分享图片",
                    enabled = !transferring,
                    onClick = { shareFile() },
                )
            }
        }
        isImage && loading -> Text(
            text = "正在加载图片…",
            fontSize = 12.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        else -> Row(
            modifier = Modifier
                .clip(RoundedCornerShape(12.dp))
                .background(MiuixTheme.colorScheme.surface)
                .clickable { openFile() }
                .padding(start = 10.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painter = rememberSymbolPainter(MiuixIcons.Symbol.File),
                contentDescription = null,
                tint = MiuixTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f, fill = false)) {
                Text(
                    text = name,
                    fontSize = 13.sp,
                    color = MiuixTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = when {
                        transferring -> "处理中…"
                        failed -> "加载失败，点击重试"
                        else -> "点击打开"
                    },
                    fontSize = 11.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
            Spacer(Modifier.width(6.dp))
            AnswerActionButton(
                icon = MiuixIcons.Symbol.Download,
                contentDescription = "保存到下载目录",
                enabled = !transferring,
                onClick = { saveToDevice() },
            )
            AnswerActionButton(
                icon = MiuixIcons.Symbol.Share,
                contentDescription = "分享文件",
                enabled = !transferring,
                onClick = { shareFile() },
            )
        }
    }
}

/** 今天 HH:mm / 昨天 HH:mm / MM-dd HH:mm。 */
private fun formatMessageTime(timestamp: Long): String {
    if (timestamp <= 0) return ""
    val zone = java.util.TimeZone.getDefault()
    val message = java.util.Calendar.getInstance(zone).apply { timeInMillis = timestamp }
    val now = java.util.Calendar.getInstance(zone)
    val sameDay = message.get(java.util.Calendar.YEAR) == now.get(java.util.Calendar.YEAR) &&
        message.get(java.util.Calendar.DAY_OF_YEAR) == now.get(java.util.Calendar.DAY_OF_YEAR)
    val yesterday = now.clone() as java.util.Calendar
    yesterday.add(java.util.Calendar.DAY_OF_YEAR, -1)
    val isYesterday = message.get(java.util.Calendar.YEAR) == yesterday.get(java.util.Calendar.YEAR) &&
        message.get(java.util.Calendar.DAY_OF_YEAR) == yesterday.get(java.util.Calendar.DAY_OF_YEAR)
    val hm = String.format(
        java.util.Locale.getDefault(),
        "%02d:%02d",
        message.get(java.util.Calendar.HOUR_OF_DAY),
        message.get(java.util.Calendar.MINUTE),
    )
    return when {
        sameDay -> hm
        isYesterday -> "昨天 $hm"
        else -> String.format(
            java.util.Locale.getDefault(),
            "%02d-%02d %s",
            message.get(java.util.Calendar.MONTH) + 1,
            message.get(java.util.Calendar.DAY_OF_MONTH),
            hm,
        )
    }
}

@Composable
private fun NoticeLine(text: String) {
    Text(
        text = text,
        fontSize = 11.sp,
        color = MiuixTheme.colorScheme.error,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
    )
}

@Composable
private fun ChatBubble(
    message: OpenClawMessage,
    mediaClient: OpenClawApi,
    configProvider: () -> OpenClawConfig,
    onRetry: () -> Unit,
    compacting: Boolean = false,
    highlighted: Boolean = false,
    retainedStreamingState: StreamingMarkdownState? = null,
) {
    val textStyle = MiuixTheme.textStyles.body1.copy(
        color = MiuixTheme.colorScheme.onSurface,
        lineHeight = 22.sp,
    )
    val highlightFill = if (highlighted) MiuixTheme.colorScheme.primary.copy(alpha = 0.08f) else Color.Transparent
    val highlightBorder = if (highlighted) MiuixTheme.colorScheme.primary.copy(alpha = 0.45f) else Color.Transparent
    if (message.role == OpenClawMessage.Role.SYSTEM) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
        ) {
            Text(
                text = message.text,
                fontSize = 11.sp,
                color = MiuixTheme.colorScheme.error,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            )
        }
        return
    }
    if (message.role == OpenClawMessage.Role.USER) {
        val attachments = remember(message.id, message.attachments, message.mediaUrl, message.mediaName) {
            message.resolvedAttachments()
        }
        val hasText = message.text.isNotBlank()
        val hasAttachments = attachments.isNotEmpty()
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.End,
        ) {
            Column(
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (hasAttachments) {
                    OpenClawUserAttachments(
                        messageId = message.id,
                        attachments = attachments,
                        client = mediaClient,
                        configProvider = configProvider,
                        highlightBorder = highlighted && !hasText,
                        highlightColor = highlightBorder,
                    )
                }
                if (hasText || !hasAttachments) {
                    Box(
                        modifier = Modifier
                            .widthIn(max = 316.dp)
                            .clip(OpenClawUserBubbleShape)
                            .background(
                                color = MiuixTheme.colorScheme.surfaceContainerHigh,
                                shape = OpenClawUserBubbleShape,
                            )
                            .then(
                                if (highlighted) Modifier.border(1.5.dp, highlightBorder, OpenClawUserBubbleShape) else Modifier,
                            )
                            .padding(horizontal = 16.dp, vertical = 10.5.dp),
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (hasText) {
                                SelectionContainer {
                                    androidx.compose.foundation.text.BasicText(
                                        text = message.text,
                                        style = textStyle,
                                    )
                                }
                            }
                            if (message.failed) {
                                Text(
                                    text = "发送失败 · 点击重试",
                                    fontSize = 11.sp,
                                    color = MiuixTheme.colorScheme.error,
                                    modifier = Modifier.clickable(onClick = onRetry),
                                )
                            } else if (message.pending) {
                                Text(
                                    text = "发送中…",
                                    fontSize = 11.sp,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                )
                            }
                        }
                    }
                } else if (message.failed) {
                    Text(
                        text = "发送失败 · 点击重试",
                        fontSize = 11.sp,
                        color = MiuixTheme.colorScheme.error,
                        modifier = Modifier
                            .clickable(onClick = onRetry)
                            .padding(horizontal = 4.dp),
                    )
                } else if (message.pending) {
                    Text(
                        text = "发送中…",
                        fontSize = 11.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
            }
        }
        return
    }
    // assistant：和主对话一样直接铺在背景上，不用气泡
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (highlighted) {
                    Modifier
                        .padding(horizontal = 12.dp, vertical = 2.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(highlightFill)
                        .border(1.dp, highlightBorder, RoundedCornerShape(16.dp))
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                } else {
                    Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
                },
            ),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (compacting) {
            Text(
                text = "正在自动压缩上下文…",
                fontSize = 11.5.sp,
                color = MiuixTheme.colorScheme.primary,
            )
        }
        val reasoning = message.reasoning
        if (!reasoning.isNullOrBlank()) {
            OpenClawReasoningBlock(
                reasoning = reasoning,
                streaming = message.streaming && message.text.isBlank(),
            )
        }
        if (message.tools.isNotEmpty()) {
            OpenClawToolsStrip(
                tools = message.tools,
                running = message.streaming,
            )
        }
        if (!message.mediaUrl.isNullOrBlank()) {
            MediaAttachment(message, mediaClient, configProvider)
        }
        if (message.text.isNotBlank()) {
            // 流式阶段接入与主对话一致的逐字显现引擎（控制速度并柔和淡入）；完成后复用意已解析文档切回可选择的静态视图，避免高度跳动
            if (message.streaming) {
                val streamState = retainedStreamingState ?: remember(message.id) { StreamingMarkdownState() }
                StreamingMarkdown(
                    state = streamState,
                    content = message.text,
                    isStreaming = true,
                    tone = MarkdownTone.Answer,
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                val completedDocument = retainedStreamingState?.snapshot?.completedDocumentFor(message.text)
                SelectionContainer {
                    StaticMarkdown(
                        content = message.text,
                        tone = MarkdownTone.Answer,
                        parsed = completedDocument,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                OpenClawAnswerActions(
                    messageId = message.id,
                    text = message.text,
                )
            }
        }
    }
}

@Composable
private fun OpenClawAnswerActions(
    messageId: String,
    text: String,
) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    var copied by remember(messageId) { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1_800)
            copied = false
        }
    }
    Row(
        modifier = Modifier
            .offset(x = (-6).dp)
            .padding(top = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AnswerActionButton(
            icon = if (copied) ChatActionIcons.Check else ChatActionIcons.Copy,
            contentDescription = if (copied) "已复制" else "复制回复",
            tint = if (copied) MiuixTheme.colorScheme.primary else null,
            onClick = {
                val manager = context.getSystemService(ClipboardManager::class.java)
                manager?.setPrimaryClip(ClipData.newPlainText("openclaw_reply", text))
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                copied = true
            },
        )
        SpeechReadAloudButton(messageId = messageId, text = text)
    }
}

@Composable
private fun OpenClawSearchBar(
    queryState: androidx.compose.foundation.text.input.TextFieldState,
    matchCount: Int,
    currentMatchIndex: Int,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onClose: () -> Unit,
) {
    val isDark = MiuixTheme.colorScheme.surface.luminance() < 0.5f
    val container = MiuixTheme.colorScheme.surfaceContainer.copy(alpha = if (isDark) 0.94f else 0.96f)
    val border = MiuixTheme.colorScheme.onSurface.copy(alpha = if (isDark) 0.14f else 0.10f)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(container)
            .border(0.5.dp, border, RoundedCornerShape(20.dp))
            .padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painter = rememberSymbolPainter(MiuixIcons.Symbol.Search),
            contentDescription = null,
            modifier = Modifier.size(18.dp),
            tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Spacer(Modifier.width(8.dp))
        Box(modifier = Modifier.weight(1f)) {
            if (queryState.text.isBlank()) {
                Text(
                    text = "搜索消息内容…",
                    fontSize = 13.5.sp,
                    color = MiuixTheme.colorScheme.disabledOnSurface,
                )
            }
            BasicTextField(
                state = queryState,
                lineLimits = TextFieldLineLimits.SingleLine,
                textStyle = MiuixTheme.textStyles.body2.copy(
                    color = MiuixTheme.colorScheme.onSurface,
                    fontSize = 13.5.sp,
                ),
                cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (queryState.text.isNotBlank()) {
            Text(
                text = if (matchCount == 0) "0" else "$currentMatchIndex/$matchCount",
                fontSize = 11.5.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(horizontal = 6.dp),
            )
        }
        IconButton(
            onClick = onPrev,
            enabled = matchCount > 0,
            minWidth = 30.dp,
            minHeight = 30.dp,
        ) {
            Icon(
                painter = rememberSymbolPainter(MiuixIcons.Symbol.CollapseList),
                contentDescription = "上一条匹配",
                modifier = Modifier.size(18.dp),
                tint = if (matchCount > 0) MiuixTheme.colorScheme.onSurface else MiuixTheme.colorScheme.disabledOnSurface,
            )
        }
        IconButton(
            onClick = onNext,
            enabled = matchCount > 0,
            minWidth = 30.dp,
            minHeight = 30.dp,
        ) {
            Icon(
                painter = rememberSymbolPainter(MiuixIcons.Symbol.ExpandList),
                contentDescription = "下一条匹配",
                modifier = Modifier.size(18.dp),
                tint = if (matchCount > 0) MiuixTheme.colorScheme.onSurface else MiuixTheme.colorScheme.disabledOnSurface,
            )
        }
        IconButton(
            onClick = onClose,
            minWidth = 30.dp,
            minHeight = 30.dp,
        ) {
            Icon(
                painter = rememberSymbolPainter(MiuixIcons.Symbol.Close1),
                contentDescription = "关闭搜索",
                modifier = Modifier.size(16.dp),
                tint = MiuixTheme.colorScheme.onSurfaceVariantActions,
            )
        }
    }
}

private fun decodeThumbnailBitmap(bytes: ByteArray, maxDimension: Int = 320): ImageBitmap? = runCatching {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    var sample = 1
    while (bounds.outWidth > 0 && bounds.outHeight > 0 &&
        (bounds.outWidth / sample > maxDimension || bounds.outHeight / sample > maxDimension)
    ) {
        sample *= 2
    }
    val options = BitmapFactory.Options().apply { inSampleSize = sample }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.asImageBitmap()
}.getOrNull()

private const val OPENCLAW_BOTTOM_SENTINEL_KEY = "openclaw-bottom-sentinel"
private const val MAX_PENDING_ATTACHMENTS = 6
private const val MAX_ATTACHMENT_BYTES = 64 * 1024 * 1024

internal data class OpenClawPendingAttachment(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val mime: String,
    val bytes: ByteArray,
    val previewBitmap: ImageBitmap? = null,
    val localPath: String? = null,
)

private val OpenClawUserBubbleShape = RoundedCornerShape(
    topStart = 22.dp, topEnd = 22.dp, bottomEnd = 4.dp, bottomStart = 22.dp,
)
