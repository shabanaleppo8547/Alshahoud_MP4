package org.lecturecompressor;

import android.content.Context;
import android.graphics.Bitmap;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.util.Size;
import android.widget.ImageView;

import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Small pictures of videos, loaded in the background and kept while the app is open. */
final class Thumbnails {
    private static final Size SIZE = new Size(640, 640);
    private final Context context;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LruCache<String, Bitmap> cache = new LruCache<>(24 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap value) { return value.getAllocationByteCount(); }
    };

    Thumbnails(Context context) { this.context = context.getApplicationContext(); }

    void show(ImageView view, String uri) {
        var known = cache.get(uri);
        if (known != null) {
            view.setImageBitmap(known);
            return;
        }
        view.setTag(uri);
        worker.execute(() -> {
            var picture = load(Uri.parse(uri));
            if (picture == null) return;
            main.post(() -> {
                cache.put(uri, picture);
                if (uri.equals(view.getTag())) view.setImageBitmap(picture);
            });
        });
    }

    void close() { worker.shutdownNow(); }

    private Bitmap load(Uri uri) {
        try {
            return context.getContentResolver().loadThumbnail(uri, SIZE, null);
        } catch (IOException | RuntimeException unavailable) {
            // Not every storage provider makes thumbnails.
        }
        try (var video = new MediaMetadataRetriever()) {
            video.setDataSource(context, uri);
            return video.getScaledFrameAtTime(-1, MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    SIZE.getWidth(), SIZE.getHeight());
        } catch (IOException | RuntimeException unreadable) {
            return null;
        }
    }
}
