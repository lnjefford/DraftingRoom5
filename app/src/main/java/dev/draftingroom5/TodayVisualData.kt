package dev.draftingroom5

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

internal data class TodayWeekDay(val date: LocalDate, val planned: Int, val completed: Int)

internal enum class TodaySection { WORKOUT, GAMES, MARKETS }

internal fun todayWeek(document: AppDocument, today: LocalDate): List<TodayWeekDay> {
    val sunday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.SUNDAY))
    return (0L..6L).map { offset ->
        val date = sunday.plusDays(offset)
        val sessions = dashboardSessions(document, date)
        TodayWeekDay(date, sessions.size, sessions.count { it.action == SessionAction.DONE })
    }
}

internal fun primaryTodayWorkout(sessions: List<DashboardSession>): DashboardSession? =
    sessions.firstOrNull { it.action == SessionAction.RESUME }
        ?: sessions.firstOrNull { it.action == SessionAction.START }
        ?: sessions.firstOrNull()

internal fun prioritizeTodaySections(
    primaryWorkout: DashboardSession?,
    hasLiveGame: Boolean,
    hasTodayGame: Boolean,
    isMarketOpen: Boolean,
): List<TodaySection> {
    val workoutActive = primaryWorkout?.action == SessionAction.RESUME
    val workoutPending = primaryWorkout?.action == SessionAction.START
    return when {
        workoutActive -> listOf(TodaySection.WORKOUT, TodaySection.GAMES, TodaySection.MARKETS)
        hasLiveGame && workoutPending -> listOf(TodaySection.GAMES, TodaySection.WORKOUT, TodaySection.MARKETS)
        hasLiveGame -> listOf(TodaySection.GAMES, TodaySection.MARKETS, TodaySection.WORKOUT)
        workoutPending -> listOf(TodaySection.WORKOUT, TodaySection.GAMES, TodaySection.MARKETS)
        hasTodayGame -> listOf(TodaySection.GAMES, TodaySection.MARKETS, TodaySection.WORKOUT)
        isMarketOpen -> listOf(TodaySection.MARKETS, TodaySection.GAMES, TodaySection.WORKOUT)
        else -> listOf(TodaySection.GAMES, TodaySection.MARKETS, TodaySection.WORKOUT)
    }
}
