package com.laplacelist.android.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.EmojiEvents
import androidx.compose.material.icons.rounded.PendingActions
import androidx.compose.material.icons.rounded.PieChart
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.laplace.ui.components.LaPlaceCard
import com.laplace.ui.components.LaPlaceDivider
import com.laplace.ui.components.LaPlaceEmptyState
import com.laplace.ui.components.LaPlaceProgressBar
import com.laplace.ui.components.LaPlaceSectionHeader
import com.laplace.ui.patterns.LaPlaceBarDatum
import com.laplace.ui.patterns.LaPlaceCompactBarChart
import com.laplace.ui.patterns.LaPlaceMetricCard
import com.laplace.ui.theme.LaPlacePalettes
import com.laplace.ui.theme.LaPlaceSpacing
import com.laplace.ui.theme.LocalLaPlaceTokens
import com.laplace.ui.theme.tabular
import com.laplacelist.android.data.ActivityItem
import com.laplacelist.android.data.AppRepository
import com.laplacelist.android.data.AppUiState
import com.laplacelist.android.data.DateHelper
import com.laplacelist.android.data.StatsOverview
import com.laplacelist.android.ui.theme.LPColors
import kotlinx.coroutines.launch

@Composable
fun StatsScreen(
    repo: AppRepository,
    uiState: AppUiState
) {
    val tokens = LocalLaPlaceTokens.current
    val scope = rememberCoroutineScope()
    var stats by remember { mutableStateOf<StatsOverview?>(null) }
    var activities by remember { mutableStateOf<List<ActivityItem>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var selectedBarId by remember { mutableStateOf<String?>(null) }

    fun load() {
        val api = repo.api ?: return
        loading = true
        scope.launch {
            stats = runCatching { api.statsOverview() }.getOrNull()
            activities = runCatching { api.activities() }.getOrDefault(emptyList())
            loading = false
        }
    }

    LaunchedEffect(uiState.data?.syncSeq) { load() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(tokens.surfaceCanvas)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = LaPlaceSpacing.lg, vertical = LaPlaceSpacing.md),
        verticalArrangement = Arrangement.spacedBy(LaPlaceSpacing.md)
    ) {
        val s = stats
        if (s == null) {
            LaPlaceEmptyState(
                icon = Icons.Rounded.BarChart,
                title = if (loading) "正在加载统计" else "无法加载统计",
                actionLabel = if (loading) null else "重试",
                onAction = if (loading) null else {
                    { load() }
                },
                isLoading = loading
            )
        } else {
            // Level progress card
            LaPlaceCard(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "等级 ${s.level} · ${s.levelTitle}",
                        style = MaterialTheme.typography.titleMedium.tabular().copy(fontWeight = FontWeight.SemiBold),
                        color = tokens.textPrimary,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = "${s.achievementScore} 积分",
                        style = MaterialTheme.typography.labelLarge.tabular(),
                        color = tokens.accent
                    )
                }
                Spacer(modifier = Modifier.height(LaPlaceSpacing.md))
                LaPlaceProgressBar(
                    progress = (s.achievementScore % 500) / 500f,
                    height = 6.dp
                )
            }

            // 2x2 Bento KPI metrics via shared LaPlaceStatsKit
            val chartColors = LaPlacePalettes.chartCategoricalColors
            Row(
                horizontalArrangement = Arrangement.spacedBy(LaPlaceSpacing.md),
                modifier = Modifier.fillMaxWidth()
            ) {
                LaPlaceMetricCard(
                    value = "${s.completionRate}",
                    unit = "%",
                    label = "任务完成率",
                    icon = Icons.Rounded.PieChart,
                    accentColor = chartColors[0],
                    modifier = Modifier.weight(1f)
                )
                LaPlaceMetricCard(
                    value = "${s.doneTasks}",
                    label = "已完成任务",
                    icon = Icons.Rounded.CheckCircle,
                    accentColor = chartColors[1],
                    modifier = Modifier.weight(1f)
                )
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(LaPlaceSpacing.md),
                modifier = Modifier.fillMaxWidth()
            ) {
                LaPlaceMetricCard(
                    value = "${s.todoTasks ?: maxOf(0, s.totalTasks - s.doneTasks)}",
                    label = "待推进任务",
                    icon = Icons.Rounded.PendingActions,
                    accentColor = chartColors[3],
                    modifier = Modifier.weight(1f)
                )
                LaPlaceMetricCard(
                    value = "${s.calendarEvents ?: (uiState.data?.calendarEvents?.size ?: 0)}",
                    label = "日历日程",
                    icon = Icons.Rounded.CalendarMonth,
                    accentColor = chartColors[2],
                    modifier = Modifier.weight(1f)
                )
            }

            // 7-day trend chart via shared LaPlaceCompactBarChart
            LaPlaceCard(modifier = Modifier.fillMaxWidth()) {
                LaPlaceSectionHeader(title = "近 7 天完成趋势")
                Spacer(modifier = Modifier.height(LaPlaceSpacing.md))
                val barData = remember(s.dailyTrend) {
                    s.dailyTrend.map { d ->
                        LaPlaceBarDatum(
                            id = d.date,
                            label = d.label,
                            value = d.completedTasks.toFloat(),
                            valueText = d.completedTasks.toString()
                        )
                    }
                }
                LaPlaceCompactBarChart(
                    bars = barData,
                    selectedBarId = selectedBarId,
                    onSelectBar = { id ->
                        selectedBarId = if (selectedBarId == id) null else id
                    },
                    accent = tokens.accent
                )
            }

            // List distribution
            val listDist = s.byList.filter { it.count > 0 }.take(8)
            if (listDist.isNotEmpty()) {
                LaPlaceCard(modifier = Modifier.fillMaxWidth()) {
                    LaPlaceSectionHeader(title = "清单分布")
                    Spacer(modifier = Modifier.height(LaPlaceSpacing.sm))
                    val maxCnt = maxOf(1, listDist.maxOf { it.count })
                    listDist.forEachIndexed { idx, item ->
                        val fallbackColor = chartColors[idx % chartColors.size]
                        val barColor = LPColors.parseHex(item.color, fallback = fallbackColor)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(LaPlaceSpacing.sm)
                        ) {
                            Text(
                                text = item.name,
                                style = MaterialTheme.typography.bodySmall,
                                color = tokens.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.width(88.dp)
                            )
                            LaPlaceProgressBar(
                                progress = item.count.toFloat() / maxCnt.toFloat(),
                                height = 8.dp,
                                color = barColor,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = item.count.toString(),
                                style = MaterialTheme.typography.labelMedium.tabular(),
                                color = tokens.textSecondary
                            )
                        }
                    }
                }
            }

            // Medals
            LaPlaceCard(modifier = Modifier.fillMaxWidth()) {
                LaPlaceSectionHeader(
                    title = "成就勋章",
                    trailing = {
                        Text(
                            text = "${s.medals.count { it.unlocked }}/${s.medals.size}",
                            style = MaterialTheme.typography.labelMedium.tabular(),
                            color = tokens.textSecondary
                        )
                    }
                )
                Spacer(modifier = Modifier.height(LaPlaceSpacing.md))
                s.medals.chunked(3).forEach { row ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = LaPlaceSpacing.xs),
                        horizontalArrangement = Arrangement.SpaceEvenly
                    ) {
                        row.forEach { medal ->
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.weight(1f)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(44.dp)
                                        .clip(CircleShape)
                                        .background(
                                            if (medal.unlocked) tokens.accentContainer else tokens.surfaceInset
                                        ),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.EmojiEvents,
                                        contentDescription = medal.name,
                                        tint = if (medal.unlocked) tokens.accent else tokens.textTertiary,
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                                Spacer(modifier = Modifier.height(LaPlaceSpacing.xs))
                                Text(
                                    text = medal.name,
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        fontWeight = if (medal.unlocked) FontWeight.SemiBold else FontWeight.Normal
                                    ),
                                    color = if (medal.unlocked) tokens.textPrimary else tokens.textSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }

            // Recent Activities
            LaPlaceCard(modifier = Modifier.fillMaxWidth()) {
                LaPlaceSectionHeader(title = "最近动态")
                Spacer(modifier = Modifier.height(LaPlaceSpacing.sm))
                if (activities.isEmpty()) {
                    Text(
                        text = "暂无动态记录",
                        style = MaterialTheme.typography.bodyMedium,
                        color = tokens.textSecondary
                    )
                } else {
                    activities.take(12).forEachIndexed { idx, act ->
                        if (idx > 0) {
                            LaPlaceDivider(modifier = Modifier.padding(vertical = LaPlaceSpacing.sm))
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = act.summary,
                                style = MaterialTheme.typography.bodyMedium,
                                color = tokens.textPrimary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(modifier = Modifier.width(LaPlaceSpacing.sm))
                            Text(
                                text = DateHelper.timePart(act.created_at).ifEmpty { DateHelper.datePart(act.created_at) },
                                style = MaterialTheme.typography.labelSmall.tabular(),
                                color = tokens.textSecondary
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(LaPlaceSpacing.xxl))
        }
    }
}
