package org.lecturecompressor;

import org.junit.Test;

import static org.junit.Assert.*;

public final class PlannerTest {
    private static Planner.Source board(int width, int height, float fps, long bitrate, boolean variable) {
        return new Planner.Source("Board.mp4", 2_000_000_000L, 3_600_000, width, height,
                fps, Planner.AVC, Planner.AAC, bitrate, 128_000, 2, 48_000,
                0.08f, 0, false, 3_600_000, variable);
    }

    @Test public void presetsMeetReferenceRangesForAStaticLecture() {
        int[][] ranges = {{900,1200},{600,900},{300,600},{180,300},{100,180}};
        for (var level : Planner.Level.values()) {
            var plan = Planner.plan(board(1920, 1080, 30, 4_300_000, false),
                    Planner.Options.defaults().withLevel(level), true);
            long size = plan.estimatedBytes() / Planner.MB;
            assertTrue(level + " size " + size, ranges[level.ordinal()][0] <= size
                    && size <= ranges[level.ordinal()][1]);
        }
        assertEquals(Planner.Level.BALANCED, Planner.Options.defaults().level());
    }

    @Test public void compactTracksCanBeCopiedAndFrameRatesAreNeverRaised() {
        var plan = Planner.plan(board(480, 854, 12, 170_000, false), Planner.Options.defaults(), false);
        assertTrue(plan.passVideo());
        assertEquals(480, plan.width());
        assertEquals(854, plan.height());
        assertEquals(12, plan.fps(), 0.01f);
    }

    @Test public void keepsVariableCadenceAndUnknownRates() {
        var options = Planner.Options.defaults();
        assertEquals(60, Planner.plan(board(1920,1080,60,4_000_000,true), options, false).fps(), .01f);
        assertEquals(0, Planner.plan(board(1920,1080,0,4_000_000,false), options, false).fps(), .01f);
    }

    @Test public void manualBitrateTakesPriorityWithWarning() {
        var options = new Planner.Options(Planner.Level.BALANCED, Planner.Mode.VIDEO,
                Planner.Codec.H264, Planner.Speed.STANDARD, -1, -1,
                2000, 128, 100, 100, 0, 0, 0, 0, "", "");
        var plan = Planner.plan(board(1920,1080,30,4_300_000,false), options, false);
        assertTrue(plan.missesTarget());
        assertEquals(2_000_000, plan.videoBps());
        assertTrue(plan.estimatedBytes() > 900_000_000);
    }

    @Test public void exactTrimAndAudioDurationDriveTheSizeEstimate() {
        var options = new Planner.Options(Planner.Level.BALANCED, Planner.Mode.AUDIO,
                Planner.Codec.SMART, Planner.Speed.STANDARD, 0, 0, 0, 0, 100,
                0, 500, 5_000, 0, 0, "", "");
        var source = new Planner.Source("Clip.mp4", 14_000_000, 11_000, 1280, 720,
                30, Planner.AVC, Planner.AAC, 4_300_000, 64_000, 1, 48_000,
                0.1f, 0, false, 2_000, false);
        var plan = Planner.plan(source, options, false);
        assertFalse(plan.video());
        assertTrue(plan.audio());
        assertEquals(1500, plan.durationMs());
        assertEquals(2000, plan.endMs());
    }

    @Test public void parsesArabicAndFractionalTrimTimes() {
        assertEquals(3_723_456, ExportForm.parseTime("٠١:٠٢:٠٣٫٤٥٦"));
        assertEquals(62_200, ExportForm.parseTime("1:02.2"));
        assertEquals(62_200, ExportForm.parseTime("62.2"));
        assertThrows(IllegalArgumentException.class, () -> ExportForm.parseTime("1:62"));
    }
}
