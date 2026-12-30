package org.lecturecompressor.engine;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public final class FastPlanTest {
    private static final long GB = 1_000_000_000L;

    @Test public void oneGigabyteRecordingAimsAtAFifth() {
        // A phone's 1080p recording: about 17 Mbps, so 1 GB lasts under 8 minutes.
        var plan = HardwarePlan.of(1920, 1080, 30, true, 470, GB, 16_800_000, 470 * 32_000L, 0);
        assertFalse(plan.raised());
        assertFalse(plan.notWorth());
        assertEquals(200e6, plan.bytes(), 12e6);
    }

    @Test public void longLectureIsNotStarvedOfBitsAndSaysSo() {
        var plan = HardwarePlan.of(1920, 1080, 30, true, 3600, GB, 2_000_000, 3600 * 16_000L, 0);
        assertTrue(plan.raised());
        assertEquals(1_100_000, plan.videoBps());
        assertTrue(plan.bytes() > 200e6);
    }

    @Test public void alreadySmallFileIsNotWorthEncodingAgain() {
        var plan = HardwarePlan.of(1280, 720, 30, false, 600, 60_000_000L, 700_000, 600 * 12_000L, 0);
        assertTrue(plan.notWorth());
    }

    @Test public void chosenSizeIsKeptEvenWhenTooSmallButFlagged() {
        var plan = HardwarePlan.of(1920, 1080, 30, true, 3600, 2 * GB, 4_000_000, 3600 * 16_000L, 200_000_000L);
        assertTrue(plan.degrades());
        assertTrue(plan.floorBytes() > 200_000_000L);
    }

    @Test public void heatOnlyStopsAtCriticalUnlessAskedAndContinueIsRespected() {
        var warn = new HeatPolicy();
        assertFalse(warn.update(HeatPolicy.SEVERE, false, false));
        assertTrue(warn.update(HeatPolicy.CRITICAL, false, false));
        assertFalse("continue is refused while critical", warn.proceed());
        assertTrue("manual resume waits", warn.update(HeatPolicy.MODERATE, false, false));
        assertTrue(warn.proceed());
        assertFalse(warn.holding());

        var early = new HeatPolicy();
        assertTrue(early.update(HeatPolicy.SEVERE, true, false));
        assertTrue(early.proceed());
        assertFalse("no immediate second stop", early.update(HeatPolicy.SEVERE, true, false));
        early.update(HeatPolicy.MODERATE, true, false);
        assertTrue(early.update(HeatPolicy.SEVERE, true, false));

        var auto = new HeatPolicy();
        assertTrue(auto.update(HeatPolicy.CRITICAL, false, true));
        assertTrue(auto.update(HeatPolicy.SEVERE, false, true));
        assertFalse(auto.update(HeatPolicy.MODERATE, false, true));
    }

    @Test public void everyEncoderFallbackKeepsThePictureAndHdrOnlyGivesUpColoursLast() {
        var sdr = EncoderLadder.of(true, false);
        assertEquals(4, sdr.size());
        assertTrue(sdr.get(0).hevc() && !sdr.get(0).plain());
        assertTrue(sdr.get(0).joins(sdr.get(1)));
        assertFalse(sdr.get(1).joins(sdr.get(2)));
        assertFalse(EncoderLadder.of(false, false).get(0).hevc());
        var hdr = EncoderLadder.of(true, true);
        assertFalse(hdr.get(0).toneMap() || hdr.get(1).toneMap());
        assertTrue(hdr.get(2).toneMap());
    }
}
