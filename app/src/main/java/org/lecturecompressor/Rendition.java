package org.lecturecompressor;

/** The qualities that can be prepared from one original in one go. */
enum Rendition {
    /** The recording's own picture size. */
    ORIGINAL("original", 0),
    /** The best version: the original size up to 1440 lines, with a stricter quality floor. */
    BEST("FHD+", 1440),
    P1080("1080p", 1080),
    P720("720p", 720),
    P480("480p", 480),
    P360("360p", 360);

    final String label;
    final int shortEdge;

    Rendition(String label, int shortEdge) {
        this.label = label;
        this.shortEdge = shortEdge;
    }

    /**
     * Pictures are never enlarged. A few missing lines (1076 instead of 1080) still count as the
     * same size, and FHD+ only makes sense for an original that is itself about Full HD.
     */
    boolean fits(SourceInfo source) {
        if (this == ORIGINAL) return true;
        int needed = this == BEST ? P1080.shortEdge : shortEdge;
        return source.shortEdge() >= needed * 0.97;
    }

    int[] size(SourceInfo source) {
        return Requests.dimensions(source.width(), source.height(), shortEdge);
    }
}
