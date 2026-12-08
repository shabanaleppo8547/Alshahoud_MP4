package org.lecturecompressor;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;

import java.text.NumberFormat;
import java.util.Locale;

final class UiLocale {
    static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("appearance", Context.MODE_PRIVATE);
    }

    static Context context(Context context) {
        var config = new Configuration();
        config.setLocale(Locale.forLanguageTag(preferences(context).getString("language", "ar")));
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

    static String codec(String codec) {
        return switch (codec) {
            case Planner.AVC -> "H.264 / AVC";
            case Planner.HEVC -> "H.265 / HEVC";
            case Planner.AAC -> "AAC";
            case "video/x-vnd.on2.vp9" -> "VP9";
            case "video/x-vnd.on2.vp8" -> "VP8";
            case "video/av01" -> "AV1";
            default -> codec;
        };
    }

    static int state(QueueStore.State state) {
        return switch (state) {
            case WAITING -> R.string.state_waiting;
            case PREPARING -> R.string.state_preparing;
            case ENCODING -> R.string.state_encoding;
            case SAVING, FINALIZING -> R.string.state_saving;
            case COMPLETE -> R.string.state_complete;
            case FAILED -> R.string.state_failed;
            case CANCELLED -> R.string.state_cancelled;
            case DELETED -> R.string.state_deleted;
        };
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
        };
    }
}
