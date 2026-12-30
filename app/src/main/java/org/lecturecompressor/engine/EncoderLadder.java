package org.lecturecompressor.engine;

import java.util.List;

/** The ways of asking a phone's encoder for the same picture, best first. Size is never reduced. */
public final class EncoderLadder {
    /**
     * @param hevc    H.265, otherwise H.264
     * @param plain   leave the encoder's own rate control instead of asking for variable bitrate
     * @param toneMap turn an HDR recording into ordinary colours
     */
    public record Step(boolean hevc, boolean plain, boolean toneMap) {
        public String label() {
            return (hevc ? "H265" : "H264") + (plain ? " plain" : " vbr") + (toneMap ? " sdr" : "");
        }

        /** True when pieces made this way can be joined with pieces made the other way. */
        public boolean joins(Step other) {
            return hevc == other.hevc && toneMap == other.toneMap;
        }
    }

    private EncoderLadder() {}

    public static List<Step> of(boolean hevcWanted, boolean hdr) {
        if (hdr) {
            return List.of(new Step(true, false, false), new Step(true, true, false),
                    new Step(false, false, true), new Step(false, true, true));
        }
        if (!hevcWanted) return List.of(new Step(false, false, false), new Step(false, true, false));
        return List.of(new Step(true, false, false), new Step(true, true, false),
                new Step(false, false, false), new Step(false, true, false));
    }
}
