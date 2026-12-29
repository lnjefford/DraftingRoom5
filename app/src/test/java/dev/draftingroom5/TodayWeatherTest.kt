package dev.draftingroom5

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

class TodayWeatherTest {
    @Test fun mapsOpenMeteoWeatherCodesToDistinctScenes() {
        assertEquals(TodayWeatherKind.CLEAR, weatherKind(0))
        assertEquals(TodayWeatherKind.CLOUDY, weatherKind(48))
        assertEquals(TodayWeatherKind.RAIN, weatherKind(61))
        assertEquals(TodayWeatherKind.SNOW, weatherKind(75))
        assertEquals(TodayWeatherKind.STORM, weatherKind(95))
        assertEquals(TodayWeatherKind.UNKNOWN, weatherKind(999))
        assertEquals(R.drawable.today_rain_night, todaySceneResource(TodayWeatherKind.RAIN, TodayDaypart.NIGHT))
        assertEquals(R.drawable.today_night, todaySceneResource(TodayWeatherKind.CLEAR, TodayDaypart.NIGHT))
        assertEquals(R.drawable.today_cloudy_day, todaySceneResource(TodayWeatherKind.CLOUDY, TodayDaypart.DAY))
        assertEquals(R.drawable.today_cloudy_night, todaySceneResource(TodayWeatherKind.CLOUDY, TodayDaypart.NIGHT))
    }

    @Test fun daypartTransitionsCoverWholeDay() {
        assertEquals(TodayDaypart.NIGHT, daypartForHour(0))
        assertEquals(TodayDaypart.DAWN, daypartForHour(6))
        assertEquals(TodayDaypart.DAY, daypartForHour(12))
        assertEquals(TodayDaypart.DUSK, daypartForHour(18))
        assertEquals(TodayDaypart.NIGHT, daypartForHour(22))
    }

    @Test fun seasonChangesAtCalendarBoundaries() {
        assertEquals(TodaySeason.WINTER, seasonForDate(LocalDate.of(2026, 2, 28)))
        assertEquals(TodaySeason.SPRING, seasonForDate(LocalDate.of(2026, 3, 1)))
        assertEquals(TodaySeason.SUMMER, seasonForDate(LocalDate.of(2026, 6, 1)))
        assertEquals(TodaySeason.AUTUMN, seasonForDate(LocalDate.of(2026, 9, 1)))
        assertEquals(TodaySeason.WINTER, seasonForDate(LocalDate.of(2026, 12, 1)))
    }

    @Test fun parsesHighLowAndUpcomingHourlySlots() {
        val payload = """{
            "current":{"time":"2026-10-01T12:15","temperature_2m":64.4,"weather_code":2},
            "daily":{"temperature_2m_max":[68.2],"temperature_2m_min":[50.6]},
            "hourly":{
                "time":["2026-10-01T12:00","2026-10-01T15:00","2026-10-01T18:00","2026-10-01T21:00"],
                "temperature_2m":[64.0,66.4,61.0,55.2],
                "weather_code":[2,1,61,2],
                "precipitation_probability":[10,15,65,20]
            }
        }"""
        val weather = parseTodayWeather("Madison, Wisconsin", payload, 1234L)
        assertEquals(64, weather.temperatureF)
        assertEquals(68, weather.highF)
        assertEquals(51, weather.lowF)
        assertEquals(listOf(15, 18, 21), weather.hourly.map { it.hour })
        assertEquals(listOf(66, 61, 55), weather.hourly.map { it.temperatureF })
        assertEquals("Rain near 6 PM (65%)", weatherForecastSummary(weather))
    }

    @Test fun summarizesDryUpcomingWindow() {
        val weather = TodayWeather(
            location = "Madison, Wisconsin",
            temperatureF = 64,
            weatherCode = 0,
            localHour = 12,
            refreshedAtMillis = 0L,
            highF = 68,
            lowF = 51,
            hourly = listOf(
                TodayHourlyForecast(15, 66, 0, 5),
                TodayHourlyForecast(18, 61, 1, 10),
                TodayHourlyForecast(21, 55, 1, 10),
            ),
        )
        assertEquals("Clear through 9 PM", weatherForecastSummary(weather))
    }
}
