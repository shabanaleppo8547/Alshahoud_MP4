package org.lecturecompressor;

import android.content.Context;
import android.media.MediaCodecInfo;
import android.net.Uri;
import android.os.Handler;
import android.os.HandlerThread;

import androidx.annotation.OptIn;
import androidx.media3.common.Effect;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.Metadata;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.effect.Presentation;
import androidx.media3.muxer.BufferInfo;
import androidx.media3.muxer.Muxer;
import androidx.media3.muxer.MuxerException;
import androidx.media3.transformer.AudioEncoderSettings;
import androidx.media3.transformer.Composition;
import androidx.media3.transformer.DefaultEncoderFactory;
import androidx.media3.transformer.DefaultMuxer;
import androidx.media3.transformer.EditedMediaItem;
import androidx.media3.transformer.EditedMediaItemSequence;
import androidx.media3.transformer.Effects;
import androidx.media3.transformer.EncoderUtil;
import androidx.media3.transformer.ExportException;
import androidx.media3.transformer.ExportResult;
import androidx.media3.transformer.ProgressHolder;
import androidx.media3.transformer.Transformer;
import androidx.media3.transformer.VideoEncoderSettings;

import com.google.common.collect.ImmutableList;

import org.lecturecompressor.engine.Control;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;

/** The fast path: the phone's own encoder through AndroidX Media3. */
@OptIn(markerClass = UnstableApi.class)
final class HardwareExport {
    /**
     * @param videoMime   requested output codec
     * @param videoBps    target bitrate
     * @param audioKbps   0 keeps the source audio (Media3 copies it when nothing changes it)
     * @param ranges      kept parts of the source in seconds
     */
    record Request(Uri input, String videoMime, int width, int height, int sourceWidth, int sourceHeight,
                   int videoBps, boolean audio, int audioKbps, boolean video, boolean hdr,
                   long durationMs, List<double[]> ranges, boolean plainRate, boolean toneMap) {}

    private HardwareExport() {}

    /**
     * @param interrupt asked while encoding; true stops this export
     * @return false when it was interrupted before finishing
     */
    static boolean run(Context context, Request request, File output, Control control, IntConsumer progress,
                       BooleanSupplier interrupt) throws IOException, ExportException {
        var thread = new HandlerThread("LectureTransformer");
        thread.start();
        var handler = new Handler(thread.getLooper());
        var future = new CompletableFuture<ExportResult>();
        var finished = new CompletableFuture<Void>();
        Transformer[] holder = new Transformer[1];
        Runnable[] poll = new Runnable[1];
        try {
            handler.post(() -> {
                try {
                    holder[0] = transformer(context, thread, request, future);
                    holder[0].start(composition(request), output.getAbsolutePath());
                    poll[0] = new Runnable() {
                        @Override public void run() {
                            if (future.isDone()) return;
                            var state = new ProgressHolder();
                            if (holder[0].getProgress(state) == Transformer.PROGRESS_STATE_AVAILABLE) {
                                progress.accept(state.progress);
                            }
                            handler.postDelayed(this, 750);
                        }
                    };
                    handler.post(poll[0]);
                } catch (RuntimeException error) {
                    future.completeExceptionally(error);
                }
            });
            while (true) {
                if (control.cancelled()) throw new Control.Cancelled();
                // MediaCodec cannot be paused, so a hold ends this piece and it is made again later.
                if (interrupt.getAsBoolean()) return false;
                try {
                    future.get(600, TimeUnit.MILLISECONDS);
                    return true;
                } catch (TimeoutException ignored) {
                    // Still encoding.
                }
            }
        } catch (ExecutionException error) {
            if (error.getCause() instanceof ExportException export) throw export;
            throw new IOException("Transformer could not start", error.getCause());
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new IOException("Export interrupted", error);
        } finally {
            handler.post(() -> {
                try {
                    if (poll[0] != null) handler.removeCallbacks(poll[0]);
                    if (holder[0] != null) holder[0].cancel();
                } finally {
                    finished.complete(null);
                }
            });
            try {
                finished.get(12, TimeUnit.SECONDS);
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
            } catch (ExecutionException | TimeoutException error) {
                throw new IOException("Transformer did not stop", error);
            } finally {
                thread.quitSafely();
            }
        }
    }

    private static Transformer transformer(Context context, HandlerThread thread, Request request,
                                           CompletableFuture<ExportResult> future) {
        var encoders = new DefaultEncoderFactory.Builder(context).setEnableFallback(true);
        if (request.video()) {
            var settings = new VideoEncoderSettings.Builder().setBitrate(request.videoBps())
                    .setiFrameIntervalSeconds(5);
            if (!request.plainRate() && EncoderUtil.getSupportedEncoders(request.videoMime()).stream().anyMatch(info ->
                    info.getCapabilitiesForType(request.videoMime()).getEncoderCapabilities()
                            .isBitrateModeSupported(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR))) {
                settings.setBitrateMode(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR);
            }
            encoders.setRequestedVideoEncoderSettings(settings.build());
        }
        if (request.audio() && request.audioKbps() > 0) {
            encoders.setRequestedAudioEncoderSettings(new AudioEncoderSettings.Builder()
                    .setBitrate(request.audioKbps() * 1000).build());
        }
        var builder = new Transformer.Builder(context).setLooper(thread.getLooper())
                .setEncoderFactory(encoders.build())
                .setUsePlatformDiagnostics(false)
                .setMuxerFactory(new PrivateMuxerFactory())
                .setMaxDelayBetweenMuxerSamplesMs(90_000)
                .addListener(new Transformer.Listener() {
                    @Override public void onCompleted(Composition composition, ExportResult result) {
                        future.complete(result);
                    }
                    @Override public void onError(Composition composition, ExportResult result,
                                                  ExportException error) {
                        future.completeExceptionally(error);
                    }
                });
        if (request.video()) builder.setVideoMimeType(request.videoMime());
        if (request.audio() && request.audioKbps() > 0) builder.setAudioMimeType("audio/mp4a-latm");
        return builder.build();
    }

    private static Composition composition(Request request) {
        List<Effect> effects = new ArrayList<>();
        if (request.video() && (request.width() != request.sourceWidth()
                || request.height() != request.sourceHeight())) {
            effects.add(Presentation.createForWidthAndHeight(request.width(), request.height(),
                    Presentation.LAYOUT_SCALE_TO_FIT));
        }
        var clips = new ArrayList<EditedMediaItem>();
        for (var range : request.ranges()) {
            long start = Math.round(range[0] * 1000);
            long end = Math.round(range[1] * 1000);
            var item = new MediaItem.Builder().setUri(request.input());
            if (start > 0 || end < request.durationMs()) {
                item.setClippingConfiguration(new MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionMs(start).setEndPositionMs(end).build());
            }
            clips.add(new EditedMediaItem.Builder(item.build())
                    .setRemoveAudio(!request.audio()).setRemoveVideo(!request.video())
                    .setEffects(new Effects(List.of(), effects)).build());
        }
        var composition = new Composition.Builder(new EditedMediaItemSequence.Builder(clips).build());
        if (request.hdr() && request.video()) {
            composition.setHdrMode(request.toneMap() ? Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL
                    : Composition.HDR_MODE_KEEP_HDR);
        }
        return composition.build();
    }

    /** Keeps orientation but does not copy container metadata such as the recording's GPS position. */
    private static final class PrivateMuxerFactory implements Muxer.Factory {
        private final DefaultMuxer.Factory delegate = new DefaultMuxer.Factory();

        @Override public ImmutableList<String> getSupportedSampleMimeTypes(int trackType) {
            return delegate.getSupportedSampleMimeTypes(trackType);
        }

        @Override public Muxer create(String path) throws MuxerException {
            Muxer muxer = delegate.create(path);
            return new Muxer() {
                @Override public int addTrack(Format format) throws MuxerException {
                    return muxer.addTrack(format);
                }
                @Override public void writeSampleData(int id, ByteBuffer data, BufferInfo info)
                        throws MuxerException {
                    muxer.writeSampleData(id, data, info);
                }
                @Override public void addMetadataEntry(Metadata.Entry entry) {
                    // Deliberately dropped.
                }
                @Override public void close() throws MuxerException { muxer.close(); }
            };
        }
    }
}
