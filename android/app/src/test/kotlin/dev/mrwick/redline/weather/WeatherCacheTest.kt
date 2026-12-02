package dev.mrwick.redline.weather

import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Tests [WeatherCache] on virtual time. The cache clock is the test scheduler's clock, so
 * `advanceTimeBy` moves both the poll loop and the staleness check.
 */
class WeatherCacheTest {

    private val minute = 60_000L

    /** Records each fetch time. Returns [outcomes][i] for the i-th call, then [default]. */
    private class FakeProvider(
        private val outcomes: List<Boolean> = emptyList(),
        private val default: Boolean = true,
        private val clockMs: () -> Long,
    ) : WeatherProvider() {
        val callTimes = mutableListOf<Long>()

        override suspend fun fetchCurrent(latitude: Double, longitude: Double): WeatherSnapshot? {
            val ok = outcomes.getOrElse(callTimes.size) { default }
            callTimes += clockMs()
            return if (ok) WeatherSnapshot(SuzukiWeather.CLOUDY, 21.0, 8.0, clockMs()) else null
        }
    }

    @Test
    fun `failed fetch retries on 1, 2, 5, 10 min then every 30 min`() = runTest {
        val provider = FakeProvider(default = false, clockMs = { testScheduler.currentTime })
        val cache = WeatherCache(provider, { 12.97 to 77.59 }, nowMs = { testScheduler.currentTime })
        try {
            cache.start(this)
            advanceTimeBy(48 * minute + 1)
            assertEquals(
                listOf(0, 1, 3, 8, 18, 48).map { it * minute },
                provider.callTimes,
            )
            assertEquals(null, cache.snapshot.value)
        } finally {
            cache.stop()
        }
    }

    @Test
    fun `success resets backoff to the 30 min cadence`() = runTest {
        // Fails at 0 and 1 min, succeeds at 3 min, fails at 33 min, then succeeds.
        val provider = FakeProvider(
            outcomes = listOf(false, false, true, false),
            default = true,
            clockMs = { testScheduler.currentTime },
        )
        val cache = WeatherCache(provider, { 12.97 to 77.59 }, nowMs = { testScheduler.currentTime })
        try {
            cache.start(this)
            advanceTimeBy(34 * minute + 1)
            // After the success at 3 min, the next poll is 30 min later (33 min), not 1 min later.
            // The failure at 33 min restarts the short retries: next poll at 34 min.
            assertEquals(
                listOf(0, 1, 3, 33, 34).map { it * minute },
                provider.callTimes,
            )
        } finally {
            cache.stop()
        }
    }

    @Test
    fun `snapshot older than 2 h is reported as no weather`() = runTest {
        val provider = FakeProvider(outcomes = listOf(true), default = false, clockMs = { testScheduler.currentTime })
        val cache = WeatherCache(provider, { 12.97 to 77.59 }, nowMs = { testScheduler.currentTime })
        try {
            cache.start(this)
            runCurrent()
            val fresh = SuzukiWeather.CLOUDY to celsiusToTempByte(21.0)
            advanceTimeBy(119 * minute)
            assertEquals(fresh, cache.currentEncoded())

            advanceTimeBy(2 * minute)
            assertEquals(SUZUKI_DEFAULT_WEATHER to 0, cache.currentEncoded())
        } finally {
            cache.stop()
        }
    }

    @Test
    fun `pause and resume still poll and keep the snapshot`() = runTest {
        val provider = FakeProvider(outcomes = listOf(true), default = true, clockMs = { testScheduler.currentTime })
        val cache = WeatherCache(provider, { 12.97 to 77.59 }, nowMs = { testScheduler.currentTime })
        try {
            cache.start(this)
            runCurrent()
            assertEquals(1, provider.callTimes.size)

            cache.pause()
            advanceTimeBy(60 * minute)
            assertEquals(1, provider.callTimes.size)

            cache.resume()
            runCurrent()
            assertEquals(2, provider.callTimes.size)
            assertEquals(SuzukiWeather.CLOUDY to celsiusToTempByte(21.0), cache.currentEncoded())
        } finally {
            cache.stop()
        }
    }
}
