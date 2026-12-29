package dev.draftingroom5

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class TodayMarketsTest {
    private val chart = """{
        "chart":{"result":[{"meta":{"symbol":"AAPL","shortName":"Apple Inc.","regularMarketPrice":123.5,
        "previousClose":120.0,"regularMarketTime":1790899200,"currency":"USD"},
        "indicators":{"quote":[{"close":[118.0,null,121.0,123.5]}]}}]}
    }"""

    @Test fun parsesLatestAvailableQuoteAndSkipsMissingChartPoints() {
        val quote = parseTodayMarketQuote("AAPL", chart)
        assertEquals(123.5, quote.price, 0.0)
        assertEquals(listOf(118.0, 121.0, 123.5), quote.points)
        assertEquals(2.9166666667, quote.changePercent!!, 0.00001)
        assertEquals(1790899200L, quote.updatedAtSeconds)
        assertEquals("Apple Inc.", quote.displayName)
    }

    @Test fun detectsUsRegularMarketHours() {
        // Thursday 2026-10-01 14:30 UTC = 10:30 AM EDT (open)
        assertTrue(isUsMarketOpen(Instant.parse("2026-10-01T14:30:00Z")))
        // Thursday 2026-10-01 21:00 UTC = 5:00 PM EDT (closed)
        assertFalse(isUsMarketOpen(Instant.parse("2026-10-01T21:00:00Z")))
        // Saturday 2026-10-03 15:00 UTC (closed)
        assertFalse(isUsMarketOpen(Instant.parse("2026-10-03T15:00:00Z")))
    }

    @Test fun rejectsMismatchedSymbolAndMissingPrice() {
        assertThrows(IllegalArgumentException::class.java) { parseTodayMarketQuote("MSFT", chart) }
        assertThrows(IllegalArgumentException::class.java) {
            parseTodayMarketQuote("AAPL", chart.replace("\"regularMarketPrice\":123.5", "\"regularMarketPrice\":null"))
        }
    }
}
