package com.idanariav.timetracker.domain

import com.idanariav.timetracker.data.ActivityItem
import com.idanariav.timetracker.data.GoalActivity
import com.idanariav.timetracker.data.Group
import com.idanariav.timetracker.data.Rule
import com.idanariav.timetracker.data.TimeWindow
import com.idanariav.timetracker.data.Session
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset

private const val M = 60_000L
private val UTC = ZoneOffset.UTC

class ActivityTotalTest {
    @Test fun totalContinuesAcrossSwitchesWhileCurrentRestarts() {
        val read1 = Session(1, 10, 0, 5 * M)
        val other = Session(2, 20, 5 * M, 8 * M)
        val read2 = Session(3, 10, 8 * M, null)
        val now = 9 * M
        assertEquals(1 * M, read2.durationMs(now))
        assertEquals(6 * M, activityTotalMs(listOf(read1, other, read2), read2, 0, 1440 * M, now))
    }

    @Test fun countsOnlyTheDayAndIncludesRunningEvenIfListIsStale() {
        val yesterday = Session(1, 10, -10 * M, 2 * M) // 2 min fall inside the day
        val running = Session(5, 10, 30 * M, null)
        assertEquals(7 * M, activityTotalMs(listOf(yesterday), running, 0, 1440 * M, 35 * M))
    }
}

class OverlapTest {
    @Test fun editedInsideRunningSplitsIt() {
        val running = Session(1, 10, startTime = 0, endTime = null)
        val plan = planOverlaps(Session(2, 20, 30 * M, 60 * M), listOf(running))
        assertEquals(listOf(running.copy(endTime = 30 * M)), plan.updates)
        assertEquals(listOf(Session(0, 10, 60 * M, null)), plan.inserts)
        assertTrue(plan.deletes.isEmpty())
    }

    @Test fun trimsBothNeighboursAndDeletesCovered() {
        val before = Session(1, 10, 0, 40 * M)
        val covered = Session(2, 11, 45 * M, 50 * M)
        val after = Session(3, 12, 55 * M, 90 * M)
        val plan = planOverlaps(Session(9, 20, 30 * M, 60 * M), listOf(before, covered, after))
        assertEquals(listOf(before.copy(endTime = 30 * M), after.copy(startTime = 60 * M)), plan.updates)
        assertEquals(listOf(covered), plan.deletes)
    }

    @Test fun savingRunningEndsEarlierRunning() {
        val old = Session(1, 10, 0, null)
        val plan = planOverlaps(Session(2, 20, 30 * M, null), listOf(old))
        assertEquals(listOf(old.copy(endTime = 30 * M)), plan.updates)
        assertTrue(plan.inserts.isEmpty())
    }

    @Test fun touchingEntriesAreUntouched() {
        val plan = planOverlaps(Session(2, 20, 30 * M, 60 * M), listOf(Session(1, 10, 0, 30 * M)))
        assertEquals(OverlapPlan(), plan)
    }
}

class StatsTest {
    @Test fun clipsToRangeAndNow() {
        val s = Session(1, 1, startTime = 0, endTime = null)
        assertEquals(50 * M, s.clippedMs(10 * M, 100 * M, now = 60 * M))
        assertEquals(0, s.clippedMs(100 * M, 200 * M, now = 60 * M))
    }

    @Test fun shortEntriesAreIgnored() {
        val sessions = listOf(Session(1, 1, 0, 30_000), Session(2, 2, 30_000, 10 * M))
        assertEquals(mapOf(2L to 10 * M - 30_000), totalsByActivity(sessions, 0, 60 * M, 60 * M, minMs = 60_000))
        assertEquals(2, totalsByActivity(sessions, 0, 60 * M, 60 * M, minMs = 0).size)
    }

    @Test fun crossMidnightSplitsAcrossDays() {
        val d1 = LocalDate.of(2026, 11, 10).startMillis(UTC)
        val d2 = d1 + 24 * 60 * M
        val sleep = Session(1, 1, d2 - 60 * M, d2 + 7 * 60 * M)
        assertEquals(60 * M, sleep.clippedMs(d1, d2, Long.MAX_VALUE))
        assertEquals(7 * 60 * M, sleep.clippedMs(d2, d2 + 24 * 60 * M, Long.MAX_VALUE))
    }
}

class PeriodTest {
    @Test fun weekStartsOnConfiguredDay() {
        val p = Period(PeriodKind.WEEK, LocalDate.of(2026, 11, 12), DayOfWeek.MONDAY)
        assertEquals(LocalDate.of(2026, 11, 9), p.first)
        assertEquals(7, p.days().size)
        assertEquals(LocalDate.of(2026, 11, 2), p.shift(-1).first)
    }

    @Test fun monthBounds() {
        val p = Period(PeriodKind.MONTH, LocalDate.of(2026, 2, 14))
        assertEquals(28, p.days().size)
        assertEquals(LocalDate.of(2026, 3, 1), p.endExclusive)
    }

    @Test fun endPickedBeforeStartRollsToNextDay() {
        val start = LocalDateTime.of(2026, 11, 10, 23, 0).toInstant(UTC).toEpochMilli()
        val end = endTimeAfter(start, 7, 0, UTC)
        assertEquals(LocalDateTime.of(2026, 11, 11, 7, 0).toInstant(UTC).toEpochMilli(), end)
        assertEquals(start + 30 * M, endTimeAfter(start, 23, 30, UTC))
    }

    @Test fun durationFormatting() {
        assertEquals("45s", formatDuration(45_000))
        assertEquals("12m", formatDuration(12 * M))
        assertEquals("1h 05m", formatDuration(65 * M))
    }
}

class SuggestTest {
    private val acts = listOf(
        ActivityItem(1, "Sleep", "😴", 0), ActivityItem(2, "Work", "💼", 0), ActivityItem(3, "TV", "📺", 0),
    )

    @Test fun wrappingWindowUsesStartDay() {
        // Fri 22:00 → 02:00 rule (Friday only)
        val r = Rule(suggestIds = listOf(1), windows = listOf(TimeWindow(days = 1 shl 4, startMinute = 22 * 60, endMinute = 2 * 60)))
        assertTrue(ruleMatches(r, LocalDateTime.of(2026, 11, 13, 23, 0), null)) // Fri 23:00
        assertTrue(ruleMatches(r, LocalDateTime.of(2026, 11, 14, 1, 0), null)) // Sat 01:00
        assertFalse(ruleMatches(r, LocalDateTime.of(2026, 11, 15, 1, 0), null)) // Sun 01:00
        assertFalse(ruleMatches(r, LocalDateTime.of(2026, 11, 13, 12, 0), null))
    }

    @Test fun afterActivityCondition() {
        val r = Rule(suggestIds = listOf(3), afterActivityIds = listOf(2))
        val now = LocalDateTime.of(2026, 11, 12, 18, 0)
        assertTrue(ruleMatches(r, now, 2))
        assertFalse(ruleMatches(r, now, 1))
        assertFalse(ruleMatches(r, now, null))
    }

    @Test fun anyOfSeveralTriggerActivities() {
        val r = Rule(suggestIds = listOf(3), afterActivityIds = listOf(1, 2))
        val now = LocalDateTime.of(2026, 11, 12, 18, 0)
        assertTrue(ruleMatches(r, now, 1))
        assertTrue(ruleMatches(r, now, 2))
        assertFalse(ruleMatches(r, now, 3))
    }

    @Test fun activityAndTimeMustBothHold() {
        // Sundays (bit 6), all day, while Work (2) runs.
        val r = Rule(suggestIds = listOf(3), afterActivityIds = listOf(2), windows = listOf(TimeWindow(days = 1 shl 6)))
        val sunday = LocalDateTime.of(2026, 11, 15, 18, 0)
        val monday = LocalDateTime.of(2026, 11, 16, 18, 0)
        assertTrue(ruleMatches(r, sunday, 2))
        assertFalse(ruleMatches(r, sunday, 1))
        assertFalse(ruleMatches(r, monday, 2))
    }

    @Test fun anyOfSeveralWindows() {
        val r = Rule(
            suggestIds = listOf(1),
            windows = listOf(
                TimeWindow(days = 0b0011111, startMinute = 7 * 60, endMinute = 9 * 60), // weekdays 7–9
                TimeWindow(days = 0b1100000, startMinute = 9 * 60, endMinute = 11 * 60), // weekends 9–11
            ),
        )
        assertTrue(ruleMatches(r, LocalDateTime.of(2026, 11, 16, 8, 0), null)) // Mon 08:00
        assertFalse(ruleMatches(r, LocalDateTime.of(2026, 11, 16, 10, 0), null)) // Mon 10:00
        assertTrue(ruleMatches(r, LocalDateTime.of(2026, 11, 15, 10, 0), null)) // Sun 10:00
        assertFalse(ruleMatches(r, LocalDateTime.of(2026, 11, 15, 8, 0), null)) // Sun 08:00
    }

    @Test fun rulesFirstThenHistoryAndRunningExcluded() {
        val now = LocalDateTime.of(2026, 11, 12, 22, 30)
        val rule = Rule(suggestIds = listOf(1), windows = listOf(TimeWindow(startMinute = 22 * 60, endMinute = 6 * 60)))
        val historyStart = LocalDateTime.of(2026, 11, 11, 22, 15).toInstant(UTC).toEpochMilli()
        val history = listOf(Session(1, 3, historyStart, historyStart + 60 * M))
        val out = suggest(acts, listOf(rule), history, running = Session(9, 2, 0, null), now, 5, UTC)
        assertEquals(listOf(1L, 3L), out.map { it.id })
    }

    @Test fun activityTriggerSuggestsItsListFirstInOrder() {
        val acts4 = acts + ActivityItem(4, "Email", "Mail", 0)
        val now = LocalDateTime.of(2026, 11, 12, 22, 30)
        val rules = listOf(
            Rule(suggestIds = listOf(1), windows = listOf(TimeWindow(startMinute = 22 * 60, endMinute = 6 * 60))), // time: Sleep
            Rule(suggestIds = listOf(4, 3), afterActivityIds = listOf(2)), // while Work: Email, TV
        )
        val whileWork = suggest(acts4, rules, emptyList(), running = Session(9, 2, 0, null), now, 3, UTC)
        assertEquals(listOf(4L, 3L, 1L), whileWork.map { it.id })
        // Not triggered when something else runs.
        val whileTv = suggest(acts4, rules, emptyList(), running = Session(9, 3, 0, null), now, 1, UTC)
        assertEquals(listOf(1L), whileTv.map { it.id })
    }

    @Test fun combinedRulesRankAboveActivityOnly() {
        val acts4 = acts + ActivityItem(4, "Email", "Mail", 0)
        val now = LocalDateTime.of(2026, 11, 12, 22, 30)
        val rules = listOf(
            Rule(suggestIds = listOf(4), afterActivityIds = listOf(2)),
            Rule(suggestIds = listOf(3), afterActivityIds = listOf(2), windows = listOf(TimeWindow(startMinute = 22 * 60, endMinute = 23 * 60))),
        )
        val out = suggest(acts4, rules, emptyList(), running = Session(9, 2, 0, null), now, 2, UTC)
        assertEquals(listOf(3L, 4L), out.map { it.id })
    }

    @Test fun idListRoundTrips() {
        val c = com.idanariav.timetracker.data.Converters()
        assertEquals(listOf(3L, 5L), c.stringToIds(c.idsToString(listOf(3L, 5L))))
        assertEquals(emptyList<Long>(), c.stringToIds(""))
        val ws = listOf(TimeWindow(31, 420, 540), TimeWindow(96, 0, 0))
        assertEquals(ws, c.stringToWindows(c.windowsToString(ws)))
        assertEquals(emptyList<TimeWindow>(), c.stringToWindows(""))
    }
}

class CsvTest {
    @Test fun escapesAndIncludesGroupAndGoals() {
        val a = ActivityItem(1, "Work, deep", "Briefcase", 0, groupId = 5)
        val csv = buildCsv(
            listOf(Session(1, 1, 0, 90 * M, "said \"hi\"")),
            mapOf(1L to a), mapOf(5L to Group(5, "Job", 0)), mapOf(1L to listOf("Focus", "Career")),
            now = 0, zone = UTC,
        )
        val line = csv.lines()[1]
        assertEquals(
            "1970-01-01,\"Work, deep\",Job,Focus; Career,1970-01-01 00:00:00,1970-01-01 01:30:00,90.00,\"said \"\"hi\"\"\"",
            line,
        )
    }
}

class GroupingTest {
    private val g1 = Group(1, "Work", 0, sortOrder = 1)
    private val g2 = Group(2, "Rest", 0, sortOrder = 2)
    private val acts = listOf(
        ActivityItem(10, "Email", "Mail", 0, groupId = 1),
        ActivityItem(11, "Commute", "Car", 0),
        ActivityItem(12, "Sleep", "Moon", 0, groupId = 2),
        ActivityItem(13, "Orphan", "Circle", 0, groupId = 99),
        ActivityItem(14, "Work", "Briefcase", 0, groupId = 1),
    )

    @Test fun sectionsFollowGroupOrderThenOther() {
        val out = groupActivities(acts, listOf(g1, g2), grouped = true)
        assertEquals(listOf(1L, 2L, null), out.map { it.group?.id })
        assertEquals(listOf(10L, 14L), out[0].activities.map { it.id })
        assertEquals(listOf(11L, 13L), out[2].activities.map { it.id })
    }

    @Test fun emptyGroupsAreDroppedAndUngroupedIsOneSection() {
        val noRest = acts.filter { it.groupId != 2L }
        assertEquals(listOf(1L, null), groupActivities(noRest, listOf(g1, g2), true).map { it.group?.id })
        assertEquals(1, groupActivities(acts, listOf(g1, g2), grouped = false).size)
        assertEquals(1, groupActivities(acts, emptyList(), grouped = true).size)
        assertTrue(groupActivities(emptyList(), listOf(g1), true).isEmpty())
    }

    @Test fun searchMatchesNameOrGroupIgnoringCase() {
        assertEquals(listOf(10L, 14L), filterActivities(acts, listOf(g1, g2), " work").map { it.id }) // group "Work" + name "Work"
        assertEquals(listOf(11L), filterActivities(acts, listOf(g1, g2), "MUTE").map { it.id })
        assertEquals(acts.size, filterActivities(acts, listOf(g1, g2), "  ").size)
    }

    @Test fun groupFilterAllOneOrOther() {
        assertEquals(acts.size, filterByGroup(acts, listOf(g1, g2), null).size)
        assertEquals(listOf(10L, 14L), filterByGroup(acts, listOf(g1, g2), 1L).map { it.id })
        assertEquals(listOf(11L, 13L), filterByGroup(acts, listOf(g1, g2), OTHER_GROUP).map { it.id })
        assertTrue(hasUngrouped(acts, listOf(g1, g2)))
    }

    @Test fun moveWithinGroupSkipsOtherGroups() {
        // Work group order is Email(10) then Work(14), with other groups' activities in between.
        val moved = moveWithinGroup(acts, acts.first { it.id == 14L }, -1)
        assertEquals(listOf(14L, 11L, 12L, 13L, 10L), moved.map { it.id })
        assertEquals(acts, moveWithinGroup(acts, acts.first { it.id == 10L }, -1)) // already first in its group
    }

    @Test fun goalsSumTheirMembersAndMayOverlap() {
        // Goal 1 = TV only (a subset of Leisure); goal 2 = TV + Reading.
        val links = listOf(GoalActivity(1, 3), GoalActivity(2, 3), GoalActivity(2, 4))
        val perActivity = mapOf(3L to 60 * M, 4L to 30 * M, 5L to 10 * M)
        assertEquals(mapOf(1L to 60 * M, 2L to 90 * M), goalTotals(links, perActivity))
    }
}

class IconSearchTest {
    private val data = parseIconCatalog(
        sequenceOf(
            "#cat\tweather\tWeather",
            "Moon\taccessibility,weather\tdark,night",
            "Bed\thome\tfurniture,hotel,sleep",
            "BedDouble\thome\tfurniture,sleep",
            "Waves\tweather\tocean,sea,swimming,water",
            "MoonStar\tweather\tnight",
            "",
        ),
    )

    @Test fun parsesCategoriesAndIcons() {
        assertEquals(listOf("weather" to "Weather"), data.categories)
        assertEquals(listOf("dark", "night"), data.icons.first { it.name == "Moon" }.tags)
    }

    @Test fun nameMatchesRankBeforeTagMatches() {
        assertEquals(listOf("Moon", "MoonStar"), searchIcons(data.icons, "moon"))
        assertEquals(listOf("Bed", "BedDouble"), searchIcons(data.icons, "sleep"))
        assertEquals(listOf("Waves"), searchIcons(data.icons, "Swimming"))
    }

    @Test fun multiWordActivityNamesAndCategories() {
        // Any word may match; e.g. an activity called "Night swim".
        assertEquals(setOf("Moon", "MoonStar", "Waves"), searchIcons(data.icons, "Night swim").toSet())
        assertEquals(listOf("Moon", "Waves", "MoonStar"), searchIcons(data.icons, "", "weather"))
        assertTrue(searchIcons(data.icons, "x").size == data.icons.size) // 1-letter queries are ignored
    }
}
