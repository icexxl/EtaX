package io.github.mangi.eta.ui.components.pane

import io.github.mangi.eta.ui.model.ConversationModeUi
import io.github.mangi.eta.ui.model.ConversationSummaryUi
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class ConversationDrawerGroupingTest {
    private val zoneId = ZoneId.of("Asia/Shanghai")
    private val today = LocalDate.of(2026, 12, 12)

    @Test
    fun recentWeekGroupsOneSectionPerDaySkippingEmptyDays() {
        val list = listOf(
            item("today-1", dayDelta = 0, hour = 15),
            item("today-2", dayDelta = 0, hour = 9),
            item("yest-1", dayDelta = 1, hour = 20),
            item("d2-1", dayDelta = 2, hour = 18),
            item("d2-2", dayDelta = 2, hour = 8),
            // 故意跳过 dayDelta = 3, 4, 5
            item("d6-1", dayDelta = 6, hour = 12),
        )

        val groups = list.groupForDrawer(today = today, zoneId = zoneId)

        assertEquals(
            listOf(
                ConversationDrawerSection.Today,
                ConversationDrawerSection.Yesterday,
                ConversationDrawerSection.RecentDate(today.minusDays(2)),
                ConversationDrawerSection.RecentDate(today.minusDays(6)),
            ),
            groups.map { it.section },
        )
        assertEquals(listOf("today-1", "today-2"), groups[0].items.map { it.id })
        assertEquals(listOf("yest-1"), groups[1].items.map { it.id })
        assertEquals(listOf("d2-1", "d2-2"), groups[2].items.map { it.id })
        assertEquals(listOf("d6-1"), groups[3].items.map { it.id })
    }

    @Test
    fun conversationsOlderThanOneWeekMergeIntoSingleUngroupedSection() {
        val crossYearMillis = LocalDate.of(2025, 12, 31)
            .atTime(10, 0)
            .atZone(zoneId)
            .toInstant()
            .toEpochMilli()
        val list = listOf(
            item("d6", dayDelta = 6, hour = 11),
            item("d7", dayDelta = 7, hour = 22),
            item("d15", dayDelta = 15, hour = 14),
            ConversationSummaryUi(
                id = "old-year",
                title = "old-year",
                preview = "",
                timeLabel = "",
                updatedAtMillis = crossYearMillis,
                mode = ConversationModeUi.Chat,
            ),
        )

        val groups = list.groupForDrawer(today = today, zoneId = zoneId)

        assertEquals(
            listOf(
                ConversationDrawerSection.RecentDate(today.minusDays(6)),
                ConversationDrawerSection.OlderThanWeek,
            ),
            groups.map { it.section },
        )
        assertEquals(listOf("d7", "d15", "old-year"), groups[1].items.map { it.id })
    }

    @Test
    fun pinnedAndActiveRunStayInTopSectionsWithoutDuplicatingHeaders() {
        val list = listOf(
            item("pinned-old", dayDelta = 30, hour = 10, isPinned = true),
            item("today-normal", dayDelta = 0, hour = 16),
            item("yest-normal", dayDelta = 1, hour = 18),
            // 即使更新时间较早，只要处于运行中就合并到单一 Today 分组
            item("active-old-ts", dayDelta = 10, hour = 9, isActiveRun = true),
            item("older-1", dayDelta = 9, hour = 12),
        )

        val groups = list.groupForDrawer(today = today, zoneId = zoneId)

        assertEquals(
            listOf(
                ConversationDrawerSection.Pinned,
                ConversationDrawerSection.Today,
                ConversationDrawerSection.Yesterday,
                ConversationDrawerSection.OlderThanWeek,
            ),
            groups.map { it.section },
        )
        assertEquals(listOf("pinned-old"), groups[0].items.map { it.id })
        assertEquals(listOf("today-normal", "active-old-ts"), groups[1].items.map { it.id })
        assertEquals(listOf("yest-normal"), groups[2].items.map { it.id })
        assertEquals(listOf("older-1"), groups[3].items.map { it.id })
    }

    @Test
    fun formatRecentDrawerDateHandlesSameYearAndCrossYear() {
        val dec12 = LocalDate.of(2026, 12, 12)
        assertEquals("12月10日", formatRecentDrawerDate(LocalDate.of(2026, 12, 10), dec12, Locale.CHINA))
        assertEquals("Dec 10", formatRecentDrawerDate(LocalDate.of(2026, 12, 10), dec12, Locale.US))

        val jan3 = LocalDate.of(2026, 1, 3)
        assertEquals("2025年12月30日", formatRecentDrawerDate(LocalDate.of(2025, 12, 30), jan3, Locale.CHINA))
    }

    private fun item(
        id: String,
        dayDelta: Long,
        hour: Int,
        isPinned: Boolean = false,
        isActiveRun: Boolean = false,
    ): ConversationSummaryUi {
        val millis = today.minusDays(dayDelta)
            .atTime(hour, 0)
            .atZone(zoneId)
            .toInstant()
            .toEpochMilli()
        return ConversationSummaryUi(
            id = id,
            title = id,
            preview = "",
            timeLabel = "",
            updatedAtMillis = millis,
            mode = ConversationModeUi.Chat,
            isPinned = isPinned,
            isActiveRun = isActiveRun,
        )
    }
}
