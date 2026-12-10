package org.lecturecompressor;

import android.content.Context;

import androidx.annotation.OptIn;
import androidx.media3.common.GlObjectsProvider;
import androidx.media3.common.GlTextureInfo;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.effect.GlEffect;
import androidx.media3.effect.GlShaderProgram;
import androidx.media3.effect.PassthroughShaderProgram;

@OptIn(markerClass = UnstableApi.class)
final class FrameRateEffect implements GlEffect {
    private final double frameIntervalUs;

    FrameRateEffect(float targetFps) {
        frameIntervalUs = 1_000_000d / targetFps;
    }

    @Override public GlShaderProgram toGlShaderProgram(Context context, boolean useHdr) {
        return new PassthroughShaderProgram() {
            private double nextFrameUs = Double.NaN;

            @Override public void queueInputFrame(GlObjectsProvider provider, GlTextureInfo texture,
                                                  long presentationTimeUs) {
                if (Double.isNaN(nextFrameUs)) nextFrameUs = presentationTimeUs;
                // Extractors round timestamps to whole microseconds.
                double elapsedUs = presentationTimeUs + 1d - nextFrameUs;
                if (elapsedUs < 0) {
                    getInputListener().onInputFrameProcessed(texture);
                    getInputListener().onReadyToAcceptInputFrame();
                    return;
                }
                nextFrameUs += (1 + Math.floor(elapsedUs / frameIntervalUs)) * frameIntervalUs;
                super.queueInputFrame(provider, texture, presentationTimeUs);
            }

            @Override public void signalEndOfCurrentInputStream() {
                nextFrameUs = Double.NaN;
                super.signalEndOfCurrentInputStream();
            }

            @Override public void flush() {
                nextFrameUs = Double.NaN;
                super.flush();
            }
        };
    }
}
