package org.lecturecompressor;

import android.net.Uri;

import org.lecturecompressor.engine.Analyzer;
import org.lecturecompressor.engine.MediaInfo;

import java.util.HashMap;
import java.util.Map;

/** A picked video that is not in the queue yet, with the settings that belong to it alone. */
final class Draft {
    final Uri uri;
    final MediaInfo info;
    final SourceInfo source;
    long startMs;
    /** 0 keeps the end of the video. */
    long endMs;
    long cutStartMs;
    long cutEndMs;
    /** Measured once per video by the estimator thread. */
    volatile Analyzer.Features features;
    /** Finished trials by {@link Estimator#key}. Main thread only. */
    final Map<String, Estimator.Result> results = new HashMap<>();

    Draft(Uri uri, MediaInfo info, SourceInfo source) {
        this.uri = uri;
        this.info = info;
        this.source = source;
    }

    void trimLike(JobSpec spec) {
        startMs = spec.startMs;
        endMs = spec.endMs;
        cutStartMs = spec.cutStartMs;
        cutEndMs = spec.cutEndMs;
    }

    /** Qualities chosen for this video alone; null follows the choice shared by the batch. */
    java.util.EnumSet<Rendition> renditions;

    boolean trimmed() { return startMs != 0 || endMs != 0 || cutEndMs != 0; }
}
