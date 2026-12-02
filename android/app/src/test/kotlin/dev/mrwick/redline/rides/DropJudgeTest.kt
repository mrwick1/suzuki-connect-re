package dev.mrwick.redline.rides

import dev.mrwick.redline.rides.DropJudge.Verdict.DROPOUT
import dev.mrwick.redline.rides.DropJudge.Verdict.KEY_OFF
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DropJudgeTest {
    @Test fun gpsSpeedAtOrAboveThresholdIsDropout() {
        assertEquals(DROPOUT, DropJudge.judge(lastBikeSpeedKmh = 0, gpsSpeedKmh = 10.0, driftM = 0.0))
        assertEquals(KEY_OFF, DropJudge.judge(lastBikeSpeedKmh = 0, gpsSpeedKmh = 9.9, driftM = 0.0))
    }

    @Test fun driftAtOrAbove150mIsDropout() {
        assertEquals(DROPOUT, DropJudge.judge(0, 0.0, 150.0))
        assertEquals(KEY_OFF, DropJudge.judge(0, 0.0, 149.9))
    }

    @Test fun walkingAwayFromParkedBikeIsKeyOff() {
        // 1.5 m/s = 5.4 km/h, 40 m away.
        assertEquals(KEY_OFF, DropJudge.judge(lastBikeSpeedKmh = 0, gpsSpeedKmh = 5.4, driftM = 40.0))
    }

    @Test fun noGpsFallsBackToLastBikeSpeed() {
        assertEquals(DROPOUT, DropJudge.judge(lastBikeSpeedKmh = 40, gpsSpeedKmh = null, driftM = null))
        assertEquals(KEY_OFF, DropJudge.judge(lastBikeSpeedKmh = 0, gpsSpeedKmh = null, driftM = null))
    }

    @Test fun gpsThatSaysStationaryBeatsLastBikeSpeed() {
        assertEquals(KEY_OFF, DropJudge.judge(lastBikeSpeedKmh = 40, gpsSpeedKmh = 0.0, driftM = 5.0))
    }

    @Test fun motionNeedsOnlyOneSignal() {
        assertTrue(DropJudge.gpsShowsMotion(30.0, null))
        assertTrue(DropJudge.gpsShowsMotion(null, 400.0))
        assertFalse(DropJudge.gpsShowsMotion(null, null))
    }

    @Test fun distanceMatchesKnownValue() {
        // 0.001 degree of latitude is about 111 m.
        assertEquals(111.2, DropJudge.distanceM(10.0, 76.0, 10.001, 76.0), 0.5)
        assertEquals(0.0, DropJudge.distanceM(10.0, 76.0, 10.0, 76.0), 0.0)
    }
}
