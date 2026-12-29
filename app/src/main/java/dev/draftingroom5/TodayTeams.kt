package dev.draftingroom5

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId

internal enum class TodayGameState { LIVE, PRE, POST }

internal data class TodayNextGame(
    val team: TodayTeam,
    val opponent: String,
    val startsAt: Instant,
    val home: Boolean,
    val timeConfirmed: Boolean,
    val teamLogo: String?,
    val opponentLogo: String?,
    val state: TodayGameState = TodayGameState.PRE,
    val teamScore: String? = null,
    val opponentScore: String? = null,
    val statusDetail: String? = null,
    val opponentAbbreviation: String? = null,
)

internal data class TodayTeamSnapshot(
    val record: String?,
    val nextGame: TodayNextGame?,
    val featuredGame: TodayNextGame? = nextGame,
)

internal data class TodayTeamPriority(
    val featured: Pair<TodayTeam, TodayTeamSnapshot>?,
    val upcoming: List<Pair<TodayTeam, TodayTeamSnapshot>>,
    val offseason: List<Pair<TodayTeam, TodayTeamSnapshot>>,
)

private data class TeamEndpoint(val sport: String, val league: String, val id: String)

private fun TodayTeam.endpoint(): TeamEndpoint = when (this) {
    TodayTeam.BREWERS -> TeamEndpoint("baseball", "mlb", "mil")
    TodayTeam.PACKERS -> TeamEndpoint("football", "nfl", "gb")
    TodayTeam.INDIANA_FOOTBALL -> TeamEndpoint("football", "college-football", "84")
    TodayTeam.INDIANA_BASKETBALL -> TeamEndpoint("basketball", "mens-college-basketball", "84")
    TodayTeam.WISCONSIN_FOOTBALL -> TeamEndpoint("football", "college-football", "275")
    TodayTeam.WISCONSIN_BASKETBALL -> TeamEndpoint("basketball", "mens-college-basketball", "275")
}

private fun parseAllTeamGames(team: TodayTeam, text: String): List<TodayNextGame> {
    val root = JSONObject(text)
    val own = root.getJSONObject("team")
    val ownId = own.getString("id")
    val ownLogo = own.optString("logo").takeIf { it.isNotBlank() }
    val events = root.optJSONArray("events") ?: return emptyList()
    return (0 until events.length()).mapNotNull { index ->
        val event = events.optJSONObject(index) ?: return@mapNotNull null
        val start = runCatching { OffsetDateTime.parse(event.getString("date")).toInstant() }
            .getOrNull() ?: return@mapNotNull null
        val competition = event.optJSONArray("competitions")?.optJSONObject(0) ?: return@mapNotNull null
        val statusType = competition.optJSONObject("status")?.optJSONObject("type")
        val state = when (statusType?.optString("state")) {
            "in" -> TodayGameState.LIVE
            "pre" -> TodayGameState.PRE
            "post" -> TodayGameState.POST
            else -> return@mapNotNull null
        }
        val competitors = competition.optJSONArray("competitors") ?: return@mapNotNull null
        val sides = (0 until competitors.length()).mapNotNull { competitors.optJSONObject(it) }
        val self = sides.firstOrNull { it.optString("id") == ownId } ?: return@mapNotNull null
        val other = sides.firstOrNull { it.optString("id") != ownId } ?: return@mapNotNull null
        val otherTeam = other.optJSONObject("team") ?: return@mapNotNull null
        val opponent = otherTeam.optString("shortDisplayName").ifBlank { otherTeam.optString("displayName") }
            .takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val opponentAbbr = otherTeam.optString("abbreviation").takeIf { it.isNotBlank() }
        val detail = statusType.optString("shortDetail").takeIf { it.isNotBlank() }
            ?: statusType.optString("detail").takeIf { it.isNotBlank() }
        TodayNextGame(
            team = team,
            opponent = opponent,
            startsAt = start,
            home = self.optString("homeAway") == "home",
            timeConfirmed = event.optBoolean("timeValid", true),
            teamLogo = ownLogo,
            opponentLogo = otherTeam.optJSONArray("logos")?.optJSONObject(0)?.optString("href")?.takeIf { it.isNotBlank() },
            state = state,
            teamScore = extractScore(self),
            opponentScore = extractScore(other),
            statusDetail = detail,
            opponentAbbreviation = opponentAbbr,
        )
    }
}

private fun extractScore(competitor: JSONObject): String? {
    val raw = competitor.opt("score") ?: return null
    return when (raw) {
        is JSONObject -> raw.optString("displayValue").ifBlank {
            raw.optDouble("value", Double.NaN).takeIf { it.isFinite() }?.toInt()?.toString().orEmpty()
        }
        is Number -> raw.toInt().toString()
        is String -> raw.trim()
        else -> ""
    }.takeIf { it.isNotBlank() }
}

internal fun parseTodayNextGame(team: TodayTeam, text: String, now: Instant): TodayNextGame? =
    parseAllTeamGames(team, text)
        .filter { it.state == TodayGameState.PRE && it.startsAt >= now }
        .minByOrNull { it.startsAt }

internal fun parseTodayFeaturedGame(team: TodayTeam, text: String, now: Instant): TodayNextGame? {
    val games = parseAllTeamGames(team, text)
    games.firstOrNull { it.state == TodayGameState.LIVE }?.let { return it }
    val nextPre = games.filter { it.state == TodayGameState.PRE && it.startsAt >= now }.minByOrNull { it.startsAt }
    val recentPost = games.filter {
        it.state == TodayGameState.POST && !it.startsAt.isAfter(now) &&
            Duration.between(it.startsAt, now) <= Duration.ofHours(16)
    }.maxByOrNull { it.startsAt }
    if (nextPre != null && Duration.between(now, nextPre.startsAt) <= Duration.ofHours(18)) return nextPre
    if (recentPost != null) return recentPost
    return nextPre
}

internal fun parseTodayTeamSnapshot(team: TodayTeam, text: String, now: Instant): TodayTeamSnapshot {
    val own = JSONObject(text).getJSONObject("team")
    val items = own.optJSONObject("record")?.optJSONArray("items")
    val overall = items?.let { records ->
        (0 until records.length()).mapNotNull { records.optJSONObject(it) }
            .firstOrNull { it.optString("type").equals("total", true) ||
                it.optString("description").equals("overall", true) }
    }
    val summary = own.optString("recordSummary").ifBlank { overall?.optString("summary").orEmpty() }.trim()
        .takeIf { it.matches(Regex("\\d+-\\d+(?:-\\d+)?")) }
    val nextGame = parseTodayNextGame(team, text, now)
    val featuredGame = parseTodayFeaturedGame(team, text, now)
    return TodayTeamSnapshot(summary, nextGame, featuredGame)
}

internal fun isGameToday(game: TodayNextGame, now: Instant, zone: ZoneId): Boolean {
    if (game.state == TodayGameState.LIVE) return true
    val today = now.atZone(zone).toLocalDate()
    val gameDate = game.startsAt.atZone(zone).toLocalDate()
    return gameDate == today
}

internal fun prioritizeTodayTeams(
    teams: List<TodayTeam>,
    snapshots: Map<TodayTeam, TodayTeamSnapshot>,
    now: Instant,
    zone: ZoneId = ZoneId.systemDefault(),
): TodayTeamPriority {
    val active = mutableListOf<Pair<TodayTeam, TodayTeamSnapshot>>()
    val offseason = mutableListOf<Pair<TodayTeam, TodayTeamSnapshot>>()
    teams.forEach { team ->
        val snap = snapshots[team]
        if (snap?.featuredGame != null) active.add(team to snap)
        else offseason.add(team to (snap ?: TodayTeamSnapshot(null, null, null)))
    }
    val userIndex = teams.withIndex().associate { it.value to it.index }
    val sortedActive = active.sortedWith(
        compareBy<Pair<TodayTeam, TodayTeamSnapshot>>(
            { (_, snap) ->
                val game = snap.featuredGame!!
                when {
                    game.state == TodayGameState.LIVE -> 0
                    game.state == TodayGameState.PRE && isGameToday(game, now, zone) -> 1
                    game.state == TodayGameState.POST -> 2
                    else -> 3
                }
            },
            { (_, snap) -> snap.featuredGame!!.startsAt },
            { (team, _) -> userIndex[team] ?: Int.MAX_VALUE },
        )
    )
    return TodayTeamPriority(
        featured = sortedActive.firstOrNull(),
        upcoming = sortedActive.drop(1),
        offseason = offseason,
    )
}

internal object TodayTeamSource {
    suspend fun fetch(team: TodayTeam, today: LocalDate, now: Instant = Instant.now()): TodayTeamSnapshot =
        withContext(Dispatchers.IO) {
            val endpoint = team.endpoint()
            val season = if (endpoint.league == "mens-college-basketball" && today.monthValue >= 7)
                today.year + 1 else today.year
            var current: TodayTeamSnapshot? = null
            for (year in season..season + 1) {
                val address = "https://site.api.espn.com/apis/site/v2/sports/${endpoint.sport}/${endpoint.league}" +
                    "/teams/${endpoint.id}/schedule?season=$year"
                val snapshot = runCatching { parseTodayTeamSnapshot(team, readTeamText(address), now) }
                    .getOrElse { error -> current?.let { return@withContext it } ?: throw error }
                if (year == season) current = snapshot
                if (snapshot.featuredGame != null || snapshot.nextGame != null) {
                    return@withContext TodayTeamSnapshot(
                        record = current?.record ?: snapshot.record,
                        nextGame = snapshot.nextGame ?: current?.nextGame,
                        featuredGame = current?.featuredGame ?: snapshot.featuredGame,
                    )
                }
            }
            current ?: TodayTeamSnapshot(null, null, null)
        }

    suspend fun logo(address: String): Bitmap? = withContext(Dispatchers.IO) {
        val url = URL(address)
        if (url.protocol != "https" || url.host != "a.espncdn.com") return@withContext null
        val bytes = readTeamBytes(address, 300_000)
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }
}

private fun readTeamText(address: String): String = readTeamBytes(address, 1_000_000).toString(Charsets.UTF_8)

private fun readTeamBytes(address: String, limit: Int): ByteArray {
    val connection = (URL(address).openConnection() as HttpURLConnection).apply {
        connectTimeout = 10_000
        readTimeout = 10_000
        requestMethod = "GET"
        setRequestProperty("Accept", "application/json,image/png")
    }
    try {
        if (connection.responseCode !in 200..299) error("Team schedule unavailable")
        return connection.inputStream.use { stream ->
            val bytes = stream.readNBytes(limit + 1)
            require(bytes.size <= limit) { "Team response too large" }
            bytes
        }
    } finally {
        connection.disconnect()
    }
}
