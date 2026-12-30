package org.lecturecompressor;

import android.graphics.SurfaceTexture;
import android.media.MediaPlayer;
import android.net.Uri;
import android.util.Log;
import android.view.Gravity;
import android.view.Surface;
import android.view.TextureView;
import android.widget.FrameLayout;

import java.io.IOException;

/**
 * One video picture with a player behind it. The player lives exactly as long as
 * its surface, so leaving the page or the app always frees the decoder.
 */
final class VideoPane extends FrameLayout implements TextureView.SurfaceTextureListener {
    interface Listener {
        /** The first picture is ready and the pane can be played. */
        void ready();
        void ended();
        void failed();
    }

    private final Uri uri;
    private final Listener listener;
    private final int videoWidth;
    private final int videoHeight;
    private MediaPlayer player;
    private boolean ready;
    private boolean audible = true;
    private long position;

    VideoPane(Ink ink, Uri uri, int width, int height, long startMs, Listener listener) {
        super(ink.context);
        this.uri = uri;
        this.listener = listener;
        videoWidth = Math.max(1, width);
        videoHeight = Math.max(1, height);
        position = startMs;
        setBackgroundColor(0xFF000000);
        var picture = new TextureView(ink.context);
        picture.setSurfaceTextureListener(this);
        addView(picture, new LayoutParams(-1, -1, Gravity.CENTER));
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec);
        int limit = getResources().getDisplayMetrics().heightPixels / 2;
        int height = MeasureSpec.getMode(heightSpec) == MeasureSpec.EXACTLY ? MeasureSpec.getSize(heightSpec)
                : (int) Math.min(limit, (long) width * videoHeight / videoWidth);
        var params = getChildAt(0).getLayoutParams();
        double scale = Math.min((double) width / videoWidth, (double) height / videoHeight);
        params.width = (int) Math.round(videoWidth * scale);
        params.height = (int) Math.round(videoHeight * scale);
        super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY));
    }

    @Override public void onSurfaceTextureAvailable(SurfaceTexture texture, int width, int height) {
        player = new MediaPlayer();
        var surface = new Surface(texture);
        try {
            player.setSurface(surface);
            player.setDataSource(getContext(), uri);
            player.setOnPreparedListener(prepared -> {
                applyVolume();
                prepared.seekTo(position, MediaPlayer.SEEK_CLOSEST);
            });
            player.setOnSeekCompleteListener(ignored -> {
                if (ready) return;
                ready = true;
                listener.ready();
            });
            player.setOnCompletionListener(ignored -> listener.ended());
            player.setOnErrorListener((ignored, what, extra) -> {
                ready = false;
                listener.failed();
                return true;
            });
            player.prepareAsync();
        } catch (IOException | RuntimeException error) {
            Log.w("LecturePlayer", "Video cannot be played here", error);
            release();
            post(listener::failed);
        } finally {
            surface.release();
        }
    }

    @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture texture) {
        release();
        return true;
    }

    @Override public void onSurfaceTextureSizeChanged(SurfaceTexture texture, int width, int height) {}
    @Override public void onSurfaceTextureUpdated(SurfaceTexture texture) {}

    private void release() {
        if (player == null) return;
        position = position();
        player.release();
        player = null;
        ready = false;
    }

    boolean ready() { return ready; }
    boolean playing() { return ready && player.isPlaying(); }
    long position() { return ready ? player.getCurrentPosition() : position; }

    void play() {
        if (ready) player.start();
    }

    void pause() {
        if (playing()) player.pause();
    }

    void seek(long ms) {
        position = ms;
        if (ready) player.seekTo(ms, MediaPlayer.SEEK_CLOSEST);
    }

    void audible(boolean value) {
        audible = value;
        if (player != null) applyVolume();
    }

    private void applyVolume() {
        player.setVolume(audible ? 1 : 0, audible ? 1 : 0);
    }
}
