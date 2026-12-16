/*
 * Copyright 2026 wangzan101
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.icexxl.etax.enhance.ui

import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.itemsIndexed
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.GridView
import top.yukonga.miuix.kmp.icon.symbol.Security2
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.icexxl.etax.enhance.safety.AppAccessStore
import io.github.mangi.eta.R
import io.github.mangi.eta.ui.components.FooterHint
import io.github.mangi.eta.ui.components.ListEmptyState
import io.github.mangi.eta.ui.components.PreferenceGroupItem
import io.github.mangi.eta.ui.components.ScaffoldPage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.InputField
import top.yukonga.miuix.kmp.basic.SearchBar
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

private data class InstalledAppEntry(
    val packageName: String,
    val label: String,
    val isSystem: Boolean,
)

@Composable
internal fun AppAccessSettingsScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val blockedPackages by AppAccessStore.blockedPackagesFlow.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }
    var includeSystemApps by rememberSaveable { mutableStateOf(false) }
    var installedApps by remember { mutableStateOf<List<InstalledAppEntry>?>(null) }

    LaunchedEffect(context) {
        AppAccessStore.init(context)
        val selfPkg = context.packageName
        installedApps = withContext(Dispatchers.IO) {
            loadInstalledApps(context.packageManager, selfPkg)
        }
    }

    val filtered = remember(installedApps, blockedPackages, query, includeSystemApps) {
        val base = installedApps.orEmpty().filter { entry ->
            includeSystemApps || !entry.isSystem || entry.packageName in blockedPackages
        }
        val trimmed = query.trim().lowercase()
        val matched = if (trimmed.isEmpty()) {
            base
        } else {
            base.filter {
                it.label.lowercase().contains(trimmed) ||
                    it.packageName.lowercase().contains(trimmed)
            }
        }
        matched.sortedWith(
            compareByDescending<InstalledAppEntry> { it.packageName in blockedPackages }
                .thenBy { it.label.lowercase() }
                .thenBy { it.packageName },
        )
    }

    val searchHint = stringResource(R.string.app_access_search_hint)
    val pageTitle = stringResource(R.string.route_app_access)

    ScaffoldPage(
        title = pageTitle,
        onBack = onBack,
        modifier = modifier,
    ) {
        item(key = "app_access_search") {
            SearchBar(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp)
                    .padding(top = 4.dp, bottom = 12.dp),
                insideMargin = DpSize(0.dp, 0.dp),
                expanded = false,
                onExpandedChange = {},
                inputField = {
                    InputField(
                        query = query,
                        onQueryChange = { query = it },
                        onSearch = { query = it },
                        expanded = false,
                        onExpandedChange = {},
                        label = searchHint,
                    )
                },
                content = {},
            )
        }

        item(key = "app_access_system_toggle") {
            PreferenceGroupItem(isFirst = true, isLast = true) {
                SwitchPreference(
                    title = stringResource(R.string.app_access_show_system_title),
                    summary = stringResource(R.string.app_access_show_system_summary),
                    checked = includeSystemApps,
                    onCheckedChange = { includeSystemApps = it },
                    startAction = {
                        Icon(
                            painter = rememberSymbolPainter(MiuixIcons.Symbol.Security2),
                            contentDescription = null,
                            modifier = Modifier.size(22.dp),
                            tint = MiuixTheme.colorScheme.primary,
                        )
                    },
                )
            }
        }

        item(key = "app_access_list_title") {
            SmallTitle(stringResource(R.string.app_access_list_title, blockedPackages.size))
        }

        when {
            installedApps == null -> {
                item(key = "app_access_loading") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 48.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        InfiniteProgressIndicator(size = 28.dp)
                    }
                }
            }

            filtered.isEmpty() -> {
                item(key = "app_access_empty") {
                    ListEmptyState(
                        title = stringResource(R.string.app_access_empty_title),
                        summary = stringResource(R.string.app_access_empty_summary),
                        icon = MiuixIcons.Symbol.GridView,
                    )
                }
            }

            else -> {
                itemsIndexed(
                    items = filtered,
                    key = { _, item -> item.packageName },
                ) { index, item ->
                    val restricted = item.packageName in blockedPackages
                    PreferenceGroupItem(
                        isFirst = index == 0,
                        isLast = index == filtered.lastIndex,
                    ) {
                        SwitchPreference(
                            title = item.label,
                            summary = item.packageName,
                            checked = restricted,
                            onCheckedChange = { blocked ->
                                AppAccessStore.setBlocked(item.packageName, blocked)
                            },
                        )
                    }
                }
            }
        }

        item(key = "app_access_footer") {
            FooterHint(text = stringResource(R.string.app_access_footer))
        }
    }
}

private fun loadInstalledApps(
    pm: PackageManager,
    selfPackage: String,
): List<InstalledAppEntry> {
    val apps = runCatching {
        pm.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(0L))
    }.getOrDefault(emptyList())
    return apps.asSequence()
        .filter { it.packageName.isNotBlank() && it.packageName != selfPackage }
        .map { info ->
            val label = runCatching { pm.getApplicationLabel(info).toString().trim() }
                .getOrNull()
                ?.takeIf { it.isNotEmpty() }
                ?: info.packageName
            val isSystem = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
                (info.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
            InstalledAppEntry(
                packageName = info.packageName,
                label = label,
                isSystem = isSystem,
            )
        }
        .distinctBy { it.packageName }
        .toList()
}
