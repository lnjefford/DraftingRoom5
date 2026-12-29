package dev.draftingroom5

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset

class TodayTeamsTest {
    private val response = """{
      "team":{"id":"8","logo":"https://a.espncdn.com/i/teamlogos/mlb/500/mil.png"},
      "events":[
        {"date":"2026-10-01T18:00Z","timeValid":true,"competitions":[{"status":{"type":{"state":"post","shortDetail":"Final"}},
          "competitors":[{"id":"8","homeAway":"home","score":{"displayValue":"5"}},{"id":"25","score":{"displayValue":"3"},"team":{"shortDisplayName":"Padres","abbreviation":"SD"}}]}]},
        {"date":"2026-10-04T00:30Z","timeValid":true,"competitions":[{"status":{"type":{"state":"pre"}},
          "competitors":[{"id":"8","homeAway":"home"},{"id":"25","team":{"shortDisplayName":"Padres","abbreviation":"SD",
          "logos":[{"href":"https://a.espncdn.com/i/teamlogos/mlb/500/sd.png"}]}}]}]}
      ]
    }"""

    @Test fun choosesNextScheduledGameWithCorrectOpponentAndVenueSide() {
        val game = parseTodayNextGame(TodayTeam.BREWERS, response, Instant.parse("2026-10-02T00:00:00Z"))!!
        assertEquals("Padres", game.opponent)
        assertEquals(true, game.home)
        assertEquals(Instant.parse("2026-10-04T00:30:00Z"), game.startsAt)
        assertEquals("https://a.espncdn.com/i/teamlogos/mlb/500/sd.png", game.opponentLogo)
        assertEquals("SD", game.opponentAbbreviation)
    }

    @Test fun featuresLiveGameWithScoreAndStatusDetail() {
        val liveResponse = """{
          "team":{"id":"8","logo":"https://a.espncdn.com/i/teamlogos/mlb/500/mil.png"},
          "events":[
            {"date":"2026-10-01T18:00Z","timeValid":true,"competitions":[{"status":{"type":{"state":"in","shortDetail":"Top 7th"}},
              "competitors":[{"id":"8","homeAway":"home","score":{"displayValue":"4"}},
              {"id":"25","score":{"displayValue":"2"},"team":{"shortDisplayName":"Padres","abbreviation":"SD"}}]}]},
            {"date":"2026-10-04T00:30Z","timeValid":true,"competitions":[{"status":{"type":{"state":"pre"}},
              "competitors":[{"id":"8","homeAway":"home"},{"id":"25","team":{"shortDisplayName":"Cubs","abbreviation":"CHC"}}]}]}
          ]
        }"""
        val snapshot = parseTodayTeamSnapshot(TodayTeam.BREWERS, liveResponse, Instant.parse("2026-10-01T20:00:00Z"))
        val featured = snapshot.featuredGame!!
        assertEquals(TodayGameState.LIVE, featured.state)
        assertEquals("4", featured.teamScore)
        assertEquals("2", featured.opponentScore)
        assertEquals("Top 7th", featured.statusDetail)
        assertEquals("Cubs", snapshot.nextGame?.opponent)
    }

    @Test fun prioritizesLiveThenTodayThenUpcomingAndSeparatesOffseason() {
        val now = Instant.parse("2026-10-01T20:00:00Z")
        val liveBrewers = TodayTeamSnapshot(
            "89-73",
            null,
            TodayNextGame(TodayTeam.BREWERS, "Padres", Instant.parse("2026-10-01T18:00:00Z"), true, true, null, null,
                state = TodayGameState.LIVE, teamScore = "4", opponentScore = "2", statusDetail = "Top 7th", opponentAbbreviation = "SD"),
        )
        val upcomingPackers = TodayTeamSnapshot(
            "3-1",
            TodayNextGame(TodayTeam.PACKERS, "Buccaneers", Instant.parse("2026-10-04T17:00:00Z"), false, true, null, null),
        )
        val offseasonHoosiers = TodayTeamSnapshot(null, null, null)
        val priority = prioritizeTodayTeams(
            teams = listOf(TodayTeam.INDIANA_BASKETBALL, TodayTeam.PACKERS, TodayTeam.BREWERS),
            snapshots = mapOf(
                TodayTeam.INDIANA_BASKETBALL to offseasonHoosiers,
                TodayTeam.PACKERS to upcomingPackers,
                TodayTeam.BREWERS to liveBrewers,
            ),
            now = now,
            zone = ZoneOffset.UTC,
        )
        assertEquals(TodayTeam.BREWERS, priority.featured?.first)
        assertEquals(listOf(TodayTeam.PACKERS), priority.upcoming.map { it.first })
        assertEquals(listOf(TodayTeam.INDIANA_BASKETBALL), priority.offseason.map { it.first })
    }

    @Test fun returnsNoGameWhenAllEventsHavePassed() {
        assertNull(parseTodayNextGame(TodayTeam.BREWERS, response, Instant.parse("2026-10-05T00:00:00Z")))
    }

    @Test fun readsOverallRecordEvenWithoutUpcomingGame() {
        val schedule = response.replace("\"logo\":", "\"recordSummary\":\"89-73\",\"logo\":")
        val snapshot = parseTodayTeamSnapshot(TodayTeam.BREWERS, schedule, Instant.parse("2026-10-05T00:00:00Z"))
        assertEquals("89-73", snapshot.record)
        assertNull(snapshot.nextGame)
    }

    @Test fun ignoresMalformedRecord() {
        val schedule = response.replace("\"logo\":", "\"recordSummary\":\"TBD\",\"logo\":")
        assertNull(parseTodayTeamSnapshot(TodayTeam.BREWERS, schedule, Instant.parse("2026-10-02T00:00:00Z")).record)
    }

    @Test fun reorderMovesOnlyWithinBounds() {
        val teams = listOf(TodayTeam.BREWERS, TodayTeam.PACKERS, TodayTeam.INDIANA_FOOTBALL)
        assertEquals(listOf(TodayTeam.PACKERS, TodayTeam.BREWERS, TodayTeam.INDIANA_FOOTBALL),
            moveTodayItem(teams, 1, -1))
        assertEquals(teams, moveTodayItem(teams, 0, -1))
    }
}
