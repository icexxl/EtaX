package io.github.icexxl.etax.enhance.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Delete
import top.yukonga.miuix.kmp.icon.symbol.DigitalStatistics
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.icexxl.etax.enhance.usage.DailyUsageEntry
import io.github.icexxl.etax.enhance.usage.UsageLedgerStore
import io.github.mangi.eta.R
import io.github.mangi.eta.ui.components.DialogActions
import io.github.mangi.eta.ui.components.ListEmptyState
import io.github.mangi.eta.ui.components.PageScaffold
import io.github.mangi.eta.ui.components.PreferenceGroupItem
import io.github.mangi.eta.ui.components.TopBarActionButton
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.glass.GlassSegmentedTabRow
import top.yukonga.miuix.kmp.glass.GlassTopAppBarDefaults
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.springAnimateToPage
import java.text.NumberFormat
import java.util.Locale

@Composable
internal fun TokenUsageScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val snapshot by UsageLedgerStore.snapshotFlow.collectAsStateWithLifecycle()
    val scrollBehavior = MiuixScrollBehavior()
    val pagerState = rememberPagerState(initialPage = 0, pageCount = { 3 })
    val coroutineScope = rememberCoroutineScope()
    var confirmClear by remember { mutableStateOf(false) }

    LaunchedEffect(context) {
        UsageLedgerStore.init(context)
    }

    val totalIn = remember(snapshot.daily) { snapshot.daily.sumOf { it.inputTokens } }
    val totalOut = remember(snapshot.daily) { snapshot.daily.sumOf { it.outputTokens } }
    val totalCached = remember(snapshot.daily) { snapshot.daily.sumOf { it.cachedTokens } }
    val totalReqs = remember(snapshot.daily) { snapshot.daily.sumOf { it.requests } }
    val formatter = remember { NumberFormat.getIntegerInstance(Locale.getDefault()) }

    PageScaffold(
        title = stringResource(R.string.route_token_usage),
        onBack = onBack,
        modifier = modifier,
        scrollBehavior = scrollBehavior,
        actions = {
            TopBarActionButton(
                icon = MiuixIcons.Symbol.Delete,
                contentDescription = stringResource(R.string.token_usage_clear),
                onClick = { confirmClear = true },
            )
        },
        topBarBottomContent = { backdrop ->
            val fallbackBackdrop = rememberLayerBackdrop()
            GlassSegmentedTabRow(
                tabs = listOf(
                    stringResource(R.string.token_usage_tab_overview),
                    stringResource(R.string.token_usage_tab_models),
                    stringResource(R.string.token_usage_tab_latency),
                ),
                selectedIndex = pagerState.targetPage,
                onSelect = { index ->
                    coroutineScope.launch { pagerState.springAnimateToPage(index) }
                },
                backdrop = backdrop ?: fallbackBackdrop,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = GlassTopAppBarDefaults.HorizontalPadding)
                    .padding(top = 6.dp, bottom = 12.dp),
            )
        },
        overlay = {
            GlassDialog(
                show = confirmClear,
                backdrop = currentGlassOverlayBackdrop(),
                title = stringResource(R.string.token_usage_clear),
                summary = stringResource(R.string.token_usage_clear_confirm),
                onDismissRequest = { confirmClear = false },
            ) {
                DialogActions(
                    confirmText = stringResource(R.string.token_usage_clear),
                    destructive = true,
                    onCancel = { confirmClear = false },
                    onConfirm = {
                        confirmClear = false
                        UsageLedgerStore.clear()
                    },
                )
            }
        },
    ) { innerPadding, activeScrollBehavior, sidePadding ->
        HorizontalPager(
            state = pagerState,
            modifier = Modifier.fillMaxSize(),
            userScrollEnabled = true,
        ) { page ->
            val padding = PaddingValues(
                top = innerPadding.calculateTopPadding() + 8.dp,
                bottom = innerPadding.calculateBottomPadding() + 24.dp,
                start = sidePadding,
                end = sidePadding,
            )
            when (page) {
                0 -> {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .nestedScroll(activeScrollBehavior.nestedScrollConnection)
                            .overScrollVertical(),
                        contentPadding = padding,
                    ) {
                        item(key = "summary_card") {
                            Card(
                                modifier = Modifier
                                    .padding(horizontal = 12.dp)
                                    .padding(bottom = 12.dp),
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        text = "Total: ${formatter.format(totalIn + totalOut)} tokens · ${formatter.format(totalReqs)} reqs",
                                        style = MiuixTheme.textStyles.title4,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Text("In: ${formatter.format(totalIn)}", style = MiuixTheme.textStyles.footnote1)
                                        Text("Out: ${formatter.format(totalOut)}", style = MiuixTheme.textStyles.footnote1)
                                        Text("Cache: ${formatter.format(totalCached)}", style = MiuixTheme.textStyles.footnote1)
                                    }
                                    if (snapshot.daily.isNotEmpty()) {
                                        DailyUsageBarChart(
                                            entries = snapshot.daily.takeLast(14),
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(120.dp)
                                                .padding(top = 6.dp),
                                        )
                                    }
                                }
                            }
                        }

                        if (snapshot.daily.isEmpty()) {
                            item(key = "daily_empty") {
                                ListEmptyState(
                                    title = stringResource(R.string.token_usage_empty_title),
                                    summary = stringResource(R.string.token_usage_empty_summary),
                                    icon = MiuixIcons.Symbol.DigitalStatistics,
                                )
                            }
                        } else {
                            val recentDays = snapshot.daily.asReversed()
                            item(key = "daily_title") { SmallTitle(stringResource(R.string.token_usage_tab_overview)) }
                            itemsIndexed(recentDays, key = { _, d -> d.date }) { idx, day ->
                                PreferenceGroupItem(isFirst = idx == 0, isLast = idx == recentDays.lastIndex) {
                                    BasicComponent(
                                        title = day.date,
                                        summary = "In ${formatter.format(day.inputTokens)} · Out ${formatter.format(day.outputTokens)} · Cache ${formatter.format(day.cachedTokens)} (${day.requests} reqs)",
                                    )
                                }
                            }
                        }
                    }
                }

                1 -> {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .nestedScroll(activeScrollBehavior.nestedScrollConnection)
                            .overScrollVertical(),
                        contentPadding = padding,
                    ) {
                        if (snapshot.models.isEmpty()) {
                            item(key = "models_empty") {
                                ListEmptyState(
                                    title = stringResource(R.string.token_usage_empty_title),
                                    summary = stringResource(R.string.token_usage_empty_summary),
                                    icon = MiuixIcons.Symbol.DigitalStatistics,
                                )
                            }
                        } else {
                            itemsIndexed(snapshot.models, key = { _, m -> m.key }) { idx, m ->
                                PreferenceGroupItem(isFirst = idx == 0, isLast = idx == snapshot.models.lastIndex) {
                                    BasicComponent(
                                        title = "[${m.source}] ${m.providerName} / ${m.modelId}",
                                        summary = "In ${formatter.format(m.inputTokens)} · Out ${formatter.format(m.outputTokens)} · Cache ${formatter.format(m.cachedTokens)} · ${m.requests} reqs",
                                    )
                                }
                            }
                        }
                    }
                }

                else -> {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .nestedScroll(activeScrollBehavior.nestedScrollConnection)
                            .overScrollVertical(),
                        contentPadding = padding,
                    ) {
                        if (snapshot.stepTimings.isEmpty()) {
                            item(key = "timing_empty") {
                                ListEmptyState(
                                    title = stringResource(R.string.token_usage_empty_title),
                                    summary = stringResource(R.string.token_usage_empty_summary),
                                    icon = MiuixIcons.Symbol.DigitalStatistics,
                                )
                            }
                        } else {
                            itemsIndexed(snapshot.stepTimings, key = { _, t -> t.operation }) { idx, item ->
                                PreferenceGroupItem(isFirst = idx == 0, isLast = idx == snapshot.stepTimings.lastIndex) {
                                    BasicComponent(
                                        title = item.operation,
                                        summary = "Count ${item.count} · Avg ${item.avgMs} ms · Max ${item.maxMs} ms",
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

@Composable
private fun DailyUsageBarChart(
    entries: List<DailyUsageEntry>,
    modifier: Modifier = Modifier,
) {
    val primary = MiuixTheme.colorScheme.primary
    val secondary = MiuixTheme.colorScheme.secondary
    val track = MiuixTheme.colorScheme.surfaceContainerHigh
    val maxTotal = remember(entries) { entries.maxOfOrNull { it.totalTokens }?.coerceAtLeast(1L) ?: 1L }

    Box(modifier = modifier) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val count = entries.size.coerceAtLeast(1)
            val gap = 6.dp.toPx()
            val barWidth = ((size.width - gap * (count - 1)) / count).coerceAtLeast(4.dp.toPx())
            entries.forEachIndexed { idx, entry ->
                val left = idx * (barWidth + gap)
                drawRoundRect(
                    color = track,
                    topLeft = Offset(left, 0f),
                    size = Size(barWidth, size.height),
                    cornerRadius = CornerRadius(4.dp.toPx()),
                )
                val totalFraction = (entry.totalTokens.toFloat() / maxTotal.toFloat()).coerceIn(0f, 1f)
                val barHeight = size.height * totalFraction
                if (barHeight > 0f) {
                    val outRatio = if (entry.totalTokens > 0L) {
                        entry.outputTokens.toFloat() / entry.totalTokens.toFloat()
                    } else 0f
                    val outHeight = barHeight * outRatio
                    val inHeight = barHeight - outHeight
                    drawRoundRect(
                        color = primary,
                        topLeft = Offset(left, size.height - barHeight),
                        size = Size(barWidth, barHeight),
                        cornerRadius = CornerRadius(4.dp.toPx()),
                    )
                    if (outHeight > 1f && inHeight >= 0f) {
                        drawRoundRect(
                            color = secondary,
                            topLeft = Offset(left, size.height - outHeight),
                            size = Size(barWidth, outHeight),
                            cornerRadius = CornerRadius(4.dp.toPx()),
                        )
                    }
                }
            }
        }
    }
}
