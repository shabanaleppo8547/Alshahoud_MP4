package org.lecturecompressor.engine;

import java.util.Locale;

/**
 * Shows an HDR recording with ordinary (BT.709) colours, so that H.264 players, old phones and
 * browsers display it correctly. Only basic per-pixel filters are used: each is a table or a
 * matrix, which is much faster on a phone than FFmpeg's general colour conversion.
 *
 * <p>The signal is turned into light, the wide BT.2020 primaries into BT.709, and the light into
 * an SDR signal. Everything up to a white page keeps its brightness; only what is brighter than
 * that (lamps, windows, reflections) is compressed.
 */
final class ToneMap {
    /** Brightness of white paper in HDR recordings, in nits (ITU-R BT.2408). */
    private static final double WHITE = 203;
    /** Light is carried in 16 bits up to this many nits; brighter parts are white anyway. */
    private static final double PEAK = 1000;
    /** Above this share of white, highlights are rolled off instead of being cut. */
    private static final double KNEE = 0.7;

    private ToneMap() {}

    static String filter(MediaInfo source) {
        boolean hlg = source.colorInfo().contains("arib-std-b67");
        return "format=gbrp16le,"
                + table(hlg ? hlgLight("(val/maxval)") : pqLight("(val/maxval)")) + ","
                + "colorchannelmixer=rr=1.6605:rg=-0.5876:rb=-0.0728:gr=-0.1246:gg=1.1329:gb=-0.0083"
                + ":br=-0.0182:bg=-0.1006:bb=1.1187,"
                + table(signal(String.format(Locale.ROOT, "(val/maxval*%.6f)", PEAK / WHITE))) + ","
                + "scale=out_color_matrix=bt709:out_range=tv,format=yuv420p,"
                + "sidedata=mode=delete,setparams=color_primaries=bt709:color_trc=bt709:colorspace=bt709:range=tv";
    }

    private static String table(String expression) {
        String value = "'" + expression + "*maxval'";
        return "lutrgb=r=" + value + ":g=" + value + ":b=" + value;
    }

    /** SMPTE ST 2084: signal to light, 1 standing for {@link #PEAK}. */
    private static String pqLight(String signal) {
        String root = "pow(" + signal + "\\,0.0126833135)";
        return String.format(Locale.ROOT, "min(1\\,%.3f*pow(max(%s-0.8359375\\,0)/(18.8515625-18.6875*%s)"
                + "\\,6.2773946361))", 10000 / PEAK, root, root);
    }

    /** ARIB STD-B67 with the system gamma of a 1000-nit display. */
    private static String hlgLight(String signal) {
        return "pow(if(lte(" + signal + "\\,0.5)\\," + signal + "*" + signal + "/3\\,(exp((" + signal
                + "-0.55991073)/0.17883277)+0.28466892)/12)\\,1.2)";
    }

    private static String signal(String light) {
        return String.format(Locale.ROOT, "pow(if(lte(%1$s\\,%2$s)\\,%1$s\\,%2$s+%3$s*(1-exp((%2$s-%1$s)/%3$s)))"
                + "\\,1/2.4)", light, KNEE, String.format(Locale.ROOT, "%.3f", 1 - KNEE));
    }
}
