package dev.draftingroom5

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

class TodayVisualDataTest {
    @Test fun weekStartsSundayAndUsesActualScheduledSessions() {
        val week = todayWeek(defaultAppDocument(), LocalDate.of(2026, 10, 1))
        assertEquals(LocalDate.of(2026, 9, 27), week.first().date)
        assertEquals(LocalDate.of(2026, 10, 3), week.last().date)
        assertEquals(listOf(0, 2, 1, 1, 1, 1, 1), week.map { it.planned })
        assertEquals(0, week.sumOf { it.completed })
    }

    @Test fun primaryWorkoutPrefersInProgressThenPendingOverDone() {
        val sessions = dashboardSessions(defaultAppDocument(), LocalDate.of(2026, 9, 28))
        val doneFirst = sessions[0].copy(action = SessionAction.DONE)
        val pendingSecond = sessions[1].copy(action = SessionAction.START)
        assertEquals(pendingSecond.occurrence, primaryTodayWorkout(listOf(doneFirst, pendingSecond))?.occurrence)
        val resumed = sessions[0].copy(action = SessionAction.RESUME)
        assertEquals(resumed.occurrence, primaryTodayWorkout(listOf(pendingSecond, resumed))?.occurrence)
    }

    @Test fun prioritizesSectionsByUrgency() {
        val session = dashboardSessions(defaultAppDocument(), LocalDate.of(2026, 10, 1)).first()
        assertEquals(
            listOf(TodaySection.WORKOUT, TodaySection.GAMES, TodaySection.MARKETS),
            prioritizeTodaySections(session.copy(action = SessionAction.RESUME), hasLiveGame = true, hasTodayGame = true, isMarketOpen = true),
        )
        assertEquals(
            listOf(TodaySection.GAMES, TodaySection.WORKOUT, TodaySection.MARKETS),
            prioritizeTodaySections(session.copy(action = SessionAction.START), hasLiveGame = true, hasTodayGame = true, isMarketOpen = true),
        )
        assertEquals(
            listOf(TodaySection.MARKETS, TodaySection.GAMES, TodaySection.WORKOUT),
            prioritizeTodaySections(session.copy(action = SessionAction.DONE), hasLiveGame = false, hasTodayGame = false, isMarketOpen = true),
        )
        assertEquals(
            listOf(TodaySection.GAMES, TodaySection.MARKETS, TodaySection.WORKOUT),
            prioritizeTodaySections(session.copy(action = SessionAction.DONE), hasLiveGame = false, hasTodayGame = true, isMarketOpen = true),
        )
    }
}
