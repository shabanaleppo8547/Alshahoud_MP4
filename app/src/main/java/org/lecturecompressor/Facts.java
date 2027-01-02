package org.lecturecompressor;

import android.content.Context;

import org.lecturecompressor.engine.MediaInfo;
import org.lecturecompressor.engine.Recipe;
import org.lecturecompressor.engine.Strategy;

/** Puts what is known about a video or a result into words. */
final class Facts {
    private Facts() {}

    /** Keeps "1920 × 1080" or "35 MB" in one piece inside right-to-left text. */
    static String ltr(String value) { return "\u2066" + value + "\u2069"; }

    /** A file name keeps its own direction. */
    static String name(String value) { return "\u2068" + value + "\u2069"; }

    static String size(int width, int height) { return ltr(width + "\u00A0×\u00A0" + height); }
    static String size(int[] size) { return size(size[0], size[1]); }
    static String clock(long ms) { return ltr(UiLocale.duration(ms)); }

    static String change(Context context, String before, String after) {
        return before.equals(after) ? after : context.getString(R.string.before_after, before, after);
    }

    /** "1.2 GB · 00:52:10 · 1920 × 1080 · H.264" */
    static String line(Context context, SourceInfo source) {
        return UiLocale.bytes(context, source.bytes()) + " · " + clock(source.durationMs()) + " · "
                + size(source.width(), source.height()) + " · " + ltr(UiLocale.codec(source.videoCodec()));
    }

    static int percentSaved(long before, long after) {
        return before <= 0 ? 0 : (int) Math.round(100.0 * (before - after) / before);
    }

    static String saving(Context context, long before, long after) {
        int saved = percentSaved(before, after);
        if (saved > 0) return context.getString(R.string.smaller_by, UiLocale.percent(context, saved));
        if (saved < 0) return context.getString(R.string.larger_by, UiLocale.percent(context, -saved));
        return context.getString(R.string.same_size);
    }

    /** Encoding time in words, rounded to what an estimate can honestly claim. */
    static String span(Context context, long seconds) {
        if (seconds < 60) return context.getString(R.string.under_a_minute);
        long minutes = Math.round(seconds / 60.0);
        var resources = context.getResources();
        if (minutes < 60) return resources.getQuantityString(R.plurals.minutes, (int) minutes, (int) minutes);
        long hours = minutes / 60;
        long rest = minutes % 60;
        String text = resources.getQuantityString(R.plurals.hours, (int) hours, (int) hours);
        return rest == 0 ? text : context.getString(R.string.hours_and_minutes, text,
                resources.getQuantityString(R.plurals.minutes, (int) rest, (int) rest));
    }

    static int mode(JobSpec.Mode mode) {
        return switch (mode) {
            case BOARD -> R.string.mode_board;
            case SMART -> R.string.mode_smart;
            case HIGHEST -> R.string.mode_highest;
            case HIGH -> R.string.mode_high;
            case BALANCED -> R.string.mode_balanced;
            case UNIFORM -> R.string.mode_uniform;
            case MAXIMUM -> R.string.mode_maximum;
            case FAST -> R.string.mode_fast;
            case LOSSLESS -> R.string.mode_lossless;
            case TARGET -> R.string.mode_target;
            case CUSTOM -> R.string.mode_custom;
            case AUDIO -> R.string.mode_audio;
        };
    }

    /** The codec the finished video will have, or null while the trials have not decided. */
    static String codec(JobSpec spec, SourceInfo source, Strategy.Plan plan) {
        if (plan != null && plan.recipe() != null) return ltr(UiLocale.codec(plan.recipe().codec().mime));
        if (spec.h264Only()) return ltr(UiLocale.codec(Recipe.Codec.H264.mime));
        if (spec.mode == JobSpec.Mode.CUSTOM) return ltr(UiLocale.codec(spec.codec.mime));
        if (spec.mode == JobSpec.Mode.FAST) {
            return ltr(UiLocale.codec(Requests.fastUsesHevc(spec)
                    ? Recipe.Codec.HEVC.mime : Recipe.Codec.H264.mime));
        }
        return null;
    }

    static int[] outputSize(JobSpec spec, SourceInfo source, Strategy.Plan plan) {
        return plan != null && plan.recipe() != null
                ? new int[]{plan.recipe().width(), plan.recipe().height()}
                : Requests.dimensions(source.width(), source.height(), spec.shortEdge);
    }

    /** What happens to the sound, and why, before anything is encoded. */
    static String sound(Context context, JobSpec spec, SourceInfo source, boolean copyable,
                        boolean small) {
        if (!source.hasAudio()) return context.getString(R.string.sound_none);
        if (spec.silent) return context.getString(R.string.sound_removed);
        if (small && copyable) return context.getString(R.string.sound_small);
        if (spec.audioKbps > 0) return context.getString(R.string.sound_convert_asked, spec.audioKbps);
        if (!copyable) {
            return context.getString(R.string.sound_convert_format, ltr(UiLocale.codec(source.audioCodec())));
        }
        // The hardware path has to decode and re-encode the sound to join two parts.
        if (spec.mode == JobSpec.Mode.FAST && spec.cutEndMs != 0) {
            return context.getString(R.string.sound_convert_join);
        }
        return context.getString(R.string.sound_copied);
    }

    static String sound(Context context, Estimator.Item item) {
        var info = item.draft().info;
        return sound(context, item.spec(), item.draft().source, info.audioCopyable(),
                item.measurable() && item.spec().audioKbps > 0 && info.audioWithin(item.spec().audioKbps));
    }

    static String sound(Context context, QueueStore.Job job) {
        return sound(context, job.spec(), job.source(), MediaInfo.copyable(job.source().audioCodec()),
                job.plan() != null && job.spec().audioKbps > 0 && job.plan().audio() == Strategy.Audio.COPIED);
    }

    /** File name with the version it stands for. */
    static String title(QueueStore.Job job) {
        String name = job.output() != null ? job.output().name()
                : job.spec().name.isEmpty() ? job.source().name() : job.spec().name;
        return job.output() != null || job.spec().rendition.isEmpty() ? name(name)
                : name(name) + " · " + ltr(job.spec().rendition);
    }

    static String folder(Context context, String destination) {
        if (destination.isEmpty()) return context.getString(R.string.default_folder);
        String id = android.provider.DocumentsContract.getTreeDocumentId(android.net.Uri.parse(destination));
        int colon = id.indexOf(':');
        String path = id.substring(colon + 1);
        String root = context.getString(id.startsWith("primary:") ? R.string.phone_storage : R.string.card_storage);
        return path.isEmpty() ? root : root + " / " + name(path);
    }
}
