package org.lecturecompressor;

import android.os.PowerManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;

import org.lecturecompressor.engine.Control;

import java.text.NumberFormat;
import java.util.EnumSet;
import java.util.Locale;

final class UiLocale {
    static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("appearance", Context.MODE_PRIVATE);
    }

    static Context context(Context context) {
        var config = new Configuration();
        // Sizes, codecs and clock times are full of Latin digits, so Arabic text uses them throughout.
        config.setLocale("ar".equals(preferences(context).getString("language", "ar"))
                ? Locale.forLanguageTag("ar-u-nu-latn") : Locale.ENGLISH);
        return context.createConfigurationContext(config);
    }

    static boolean arabic(Context context) {
        return "ar".equals(context.getResources().getConfiguration().getLocales().get(0).getLanguage());
    }

    static String bytes(Context context, long size) {
        if (size <= 0) return context.getString(R.string.unknown);
        if (size < 100_000) return context.getString(R.string.units_kb, decimal(context, size / 1_000.0));
        return size >= 1_000_000_000L
                ? context.getString(R.string.units_gb, decimal(context, size / 1_000_000_000.0))
                : context.getString(R.string.units_mb, decimal(context, size / 1_000_000.0));
    }

    static String bitrate(Context context, long bits) {
        return bits > 0 ? context.getString(R.string.bitrate_value, decimal(context, bits / 1000.0))
                : context.getString(R.string.unknown);
    }

    static String decimal(Context context, double value) {
        var result = NumberFormat.getNumberInstance(context.getResources().getConfiguration().getLocales().get(0));
        result.setMaximumFractionDigits(1);
        return result.format(value);
    }

    static String percent(Context context, double value) {
        var result = NumberFormat.getPercentInstance(context.getResources().getConfiguration().getLocales().get(0));
        return result.format(value / 100);
    }

    static String duration(long ms) {
        long seconds = Math.max(0, ms / 1000);
        return String.format(Locale.ROOT, "%02d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60);
    }

    /** Accepts both ffmpeg codec names and Android MIME types. */
    static String codec(String codec) {
        return switch (codec) {
            case "h264", "video/avc" -> "H.264";
            case "hevc", "video/hevc" -> "H.265 / HEVC";
            case "av1", "video/av01" -> "AV1";
            case "vp9", "video/x-vnd.on2.vp9" -> "VP9";
            case "vp8", "video/x-vnd.on2.vp8" -> "VP8";
            case "mpeg4", "video/mp4v-es" -> "MPEG-4";
            case "aac", "audio/mp4a-latm" -> "AAC";
            case "mp3", "audio/mpeg" -> "MP3";
            case "opus", "audio/opus" -> "Opus";
            case "vorbis", "audio/vorbis" -> "Vorbis";
            case "ac3", "audio/ac3" -> "AC-3";
            case "eac3", "audio/eac3" -> "E-AC-3";
            case "pcm_s16le" -> "PCM";
            default -> codec;
        };
    }

    static int state(QueueStore.State state) {
        return switch (state) {
            case WAITING -> R.string.state_waiting;
            case PREPARING -> R.string.state_preparing;
            case ANALYZING -> R.string.state_analyzing;
            case ENCODING -> R.string.state_encoding;
            case SAVING, FINALIZING -> R.string.state_saving;
            case COMPLETE -> R.string.state_complete;
            case FAILED -> R.string.state_failed;
            case CANCELLED -> R.string.state_cancelled;
            case DELETED -> R.string.state_deleted;
            case SKIPPED -> R.string.state_skipped;
        };
    }

    static int hold(EnumSet<Control.Hold> holds) {
        if (holds.contains(Control.Hold.USER)) return R.string.hold_user;
        if (holds.contains(Control.Hold.HEAT)) return R.string.hold_heat;
        return R.string.hold_battery;
    }

    /** A sentence about the phone's heat as Android reports it, or 0 when there is nothing to say. */
    static int heat(int status, boolean stopped) {
        if (status >= PowerManager.THERMAL_STATUS_CRITICAL) return R.string.heat_critical;
        if (status >= PowerManager.THERMAL_STATUS_SEVERE) {
            return stopped ? R.string.heat_severe_stopped : R.string.heat_severe;
        }
        if (stopped) return R.string.heat_cooled;
        return status >= PowerManager.THERMAL_STATUS_MODERATE ? R.string.heat_moderate : 0;
    }

    static int problem(QueueStore.Problem problem) {
        return switch (problem) {
            case NONE -> 0;
            case INTERRUPTED -> R.string.problem_interrupted;
            case SOURCE -> R.string.problem_source;
            case SPACE -> R.string.problem_space;
            case CODEC -> R.string.problem_codec;
            case SAVE -> R.string.problem_save;
            case LARGER -> R.string.problem_larger;
            case HEAT -> R.string.problem_heat;
            case SYSTEM -> R.string.problem_system;
            case OUTPUT -> R.string.problem_output;
            case NOT_WORTH -> R.string.problem_not_worth;
            case HDR -> R.string.problem_hdr;
            case TARGET -> R.string.problem_target;
        };
    }
}
