package org.lecturecompressor;

import android.net.Uri;

final class Draft {
    final Uri uri;
    final Planner.Source source;
    Planner.Options options;

    Draft(Uri uri, Planner.Source source, Planner.Options options) {
        this.uri = uri;
        this.source = source;
        this.options = options;
    }

    Planner.Plan plan(boolean hevc) {
        return Planner.plan(source, options, hevc);
    }
}
