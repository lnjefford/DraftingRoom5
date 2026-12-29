package dev.draftingroom5

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

/** Local warm cache for Today weather, market quotes, and team snapshots so cold opens render immediately. */
internal class TodayCache(context: Context) {
    private val preferences = context.getSharedPreferences("today-cache", Context.MODE_PRIVATE)

    fun loadWeather(): TodayWeather? = runCatching {
        val raw = preferences.getString("weather", null) ?: return null
        decodeWeather(JSONObject(raw))
    }.getOrNull()

    fun saveWeather(weather: TodayWeather) {
        runCatching { preferences.edit().putString("weather", encodeWeather(weather).toString()).apply() }
    }

    fun loadQuotes(symbols: List<String>): Map<String, TodayMarketQuote> = runCatching {
        val raw = preferences.getString("quotes", null) ?: return emptyMap()
        val obj = JSONObject(raw)
        symbols.mapNotNull { symbol ->
            val item = obj.optJSONObject(symbol) ?: return@mapNotNull null
            symbol to decodeQuote(symbol, item)
        }.toMap()
    }.getOrDefault(emptyMap())

    fun saveQuotes(quotes: Map<String, TodayMarketQuote>) {
        runCatching {
            val obj = JSONObject()
            quotes.forEach { (symbol, quote) -> obj.put(symbol, encodeQuote(quote)) }
            preferences.edit().putString("quotes", obj.toString()).apply()
        }
    }

    fun loadTeams(teams: List<TodayTeam>): Map<TodayTeam, TodayTeamSnapshot> = runCatching {
        val raw = preferences.getString("teams", null) ?: return emptyMap()
        val obj = JSONObject(raw)
        teams.mapNotNull { team ->
            val item = obj.optJSONObject(team.name) ?: return@mapNotNull null
            team to decodeTeamSnapshot(team, item)
        }.toMap()
    }.getOrDefault(emptyMap())

    fun saveTeams(snapshots: Map<TodayTeam, TodayTeamSnapshot>) {
        runCatching {
            val obj = JSONObject()
            snapshots.forEach { (team, snapshot) -> obj.put(team.name, encodeTeamSnapshot(snapshot)) }
            preferences.edit().putString("teams", obj.toString()).apply()
        }
    }
}

private fun encodeWeather(weather: TodayWeather): JSONObject = JSONObject().apply {
    put("location", weather.location)
    put("temperatureF", weather.temperatureF)
    put("weatherCode", weather.weatherCode)
    put("localHour", weather.localHour)
    put("refreshedAtMillis", weather.refreshedAtMillis)
    weather.highF?.let { put("highF", it) }
    weather.lowF?.let { put("lowF", it) }
    put("hourly", JSONArray().apply {
        weather.hourly.forEach { slot ->
            put(JSONObject().apply {
                put("hour", slot.hour)
                put("temperatureF", slot.temperatureF)
                put("weatherCode", slot.weatherCode)
                slot.precipitationProbability?.let { put("precip", it) }
            })
        }
    })
}

private fun decodeWeather(obj: JSONObject): TodayWeather {
    val hourlyArray = obj.optJSONArray("hourly")
    val hourly = if (hourlyArray == null) emptyList() else (0 until hourlyArray.length()).mapNotNull { i ->
        val slot = hourlyArray.optJSONObject(i) ?: return@mapNotNull null
        TodayHourlyForecast(
            hour = slot.getInt("hour"),
            temperatureF = slot.getInt("temperatureF"),
            weatherCode = slot.getInt("weatherCode"),
            precipitationProbability = if (slot.has("precip")) slot.getInt("precip") else null,
        )
    }
    return TodayWeather(
        location = obj.getString("location"),
        temperatureF = obj.getInt("temperatureF"),
        weatherCode = obj.getInt("weatherCode"),
        localHour = obj.getInt("localHour"),
        refreshedAtMillis = obj.getLong("refreshedAtMillis"),
        highF = if (obj.has("highF")) obj.getInt("highF") else null,
        lowF = if (obj.has("lowF")) obj.getInt("lowF") else null,
        hourly = hourly,
    )
}

private fun encodeQuote(quote: TodayMarketQuote): JSONObject = JSONObject().apply {
    put("price", quote.price)
    quote.previousClose?.let { put("previousClose", it) }
    put("currency", quote.currency)
    put("updatedAtSeconds", quote.updatedAtSeconds)
    quote.displayName?.let { put("displayName", it) }
    put("points", JSONArray().apply { quote.points.forEach(::put) })
}

private fun decodeQuote(symbol: String, obj: JSONObject): TodayMarketQuote {
    val pointsArr = obj.optJSONArray("points")
    val points = if (pointsArr == null) emptyList() else (0 until pointsArr.length()).mapNotNull {
        pointsArr.optDouble(it, Double.NaN).takeIf(Double::isFinite)
    }
    return TodayMarketQuote(
        symbol = symbol,
        price = obj.getDouble("price"),
        previousClose = if (obj.has("previousClose")) obj.getDouble("previousClose") else null,
        currency = obj.optString("currency"),
        updatedAtSeconds = obj.getLong("updatedAtSeconds"),
        points = points,
        displayName = obj.optString("displayName").takeIf { it.isNotBlank() },
    )
}

private fun encodeTeamSnapshot(snapshot: TodayTeamSnapshot): JSONObject = JSONObject().apply {
    snapshot.record?.let { put("record", it) }
    snapshot.nextGame?.let { put("nextGame", encodeGame(it)) }
    snapshot.featuredGame?.let { put("featuredGame", encodeGame(it)) }
}

private fun decodeTeamSnapshot(team: TodayTeam, obj: JSONObject): TodayTeamSnapshot {
    val next = obj.optJSONObject("nextGame")?.let { decodeGame(team, it) }
    val featured = obj.optJSONObject("featuredGame")?.let { decodeGame(team, it) } ?: next
    return TodayTeamSnapshot(
        record = obj.optString("record").takeIf { it.isNotBlank() },
        nextGame = next,
        featuredGame = featured,
    )
}

private fun encodeGame(game: TodayNextGame): JSONObject = JSONObject().apply {
    put("opponent", game.opponent)
    put("startsAtMillis", game.startsAt.toEpochMilli())
    put("home", game.home)
    put("timeConfirmed", game.timeConfirmed)
    game.teamLogo?.let { put("teamLogo", it) }
    game.opponentLogo?.let { put("opponentLogo", it) }
    put("state", game.state.name)
    game.teamScore?.let { put("teamScore", it) }
    game.opponentScore?.let { put("opponentScore", it) }
    game.statusDetail?.let { put("statusDetail", it) }
    game.opponentAbbreviation?.let { put("opponentAbbreviation", it) }
}

private fun decodeGame(team: TodayTeam, obj: JSONObject): TodayNextGame = TodayNextGame(
    team = team,
    opponent = obj.getString("opponent"),
    startsAt = Instant.ofEpochMilli(obj.getLong("startsAtMillis")),
    home = obj.getBoolean("home"),
    timeConfirmed = obj.optBoolean("timeConfirmed", true),
    teamLogo = obj.optString("teamLogo").takeIf { it.isNotBlank() },
    opponentLogo = obj.optString("opponentLogo").takeIf { it.isNotBlank() },
    state = runCatching { TodayGameState.valueOf(obj.optString("state", "PRE")) }.getOrDefault(TodayGameState.PRE),
    teamScore = obj.optString("teamScore").takeIf { it.isNotBlank() },
    opponentScore = obj.optString("opponentScore").takeIf { it.isNotBlank() },
    statusDetail = obj.optString("statusDetail").takeIf { it.isNotBlank() },
    opponentAbbreviation = obj.optString("opponentAbbreviation").takeIf { it.isNotBlank() },
)
