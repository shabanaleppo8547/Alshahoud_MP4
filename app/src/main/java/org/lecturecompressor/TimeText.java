package org.lecturecompressor;

import java.util.Locale;

/** Reads what people type, with Latin or Arabic digits. */
final class TimeText {
    private TimeText() {}

    /** A whole number, or -1. */
    static int wholeNumber(String raw) {
        try {
            return Integer.parseInt(digits(raw.trim()));
        } catch (NumberFormatException error) {
            return -1;
        }
    }

    /** "1:02:03.5", "2:03" or plain seconds, in milliseconds; -1 when it is not a time. */
    static long parse(String raw) {
        String[] units = digits(raw.trim()).replace('٫', '.').split(":", -1);
        if (units.length > 3) return -1;
        double seconds = 0;
        try {
            for (int i = 0; i < units.length; i++) {
                double value = Double.parseDouble(units[i]);
                if (!(value >= 0) || value > 360_000 || i > 0 && value >= 60) return -1;
                seconds = seconds * 60 + value;
            }
        } catch (NumberFormatException error) {
            return -1;
        }
        return Math.round(seconds * 1000);
    }

    static String format(long ms) {
        String text = UiLocale.duration(ms);
        return ms % 1000 == 0 ? text : text + String.format(Locale.ROOT, ".%d", ms % 1000 / 100);
    }

    private static String digits(String value) {
        var result = new StringBuilder(value.length());
        for (char c : value.toCharArray()) {
            int digit = Character.digit(c, 10);
            result.append(digit < 0 ? c : (char) ('0' + digit));
        }
        return result.toString();
    }
}
