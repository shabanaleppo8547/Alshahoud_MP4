package org.lecturecompressor;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.system.Os;
import android.os.StatFs;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.function.IntConsumer;

final class OutputFiles {
    interface Checkpoint { void check() throws IOException; }

    static final String SUBFOLDER = "Lecture Compressor";
    static final long RESERVE = 64L * 1_000_000L;

    private OutputFiles() {}

    static File staging(Context context) {
        return new File(context.getNoBackupFilesDir(), "staging");
    }

    /** Per-job folder with finished chunks, kept until the job ends so it can resume. */
    static File work(Context context, String id) {
        return new File(context.getNoBackupFilesDir(), "work/" + id);
    }

    static void deleteTree(File folder) {
        File[] files = folder.listFiles();
        if (files != null) {
            for (File file : files) deleteTree(file);
        }
        if (folder.exists() && !folder.delete()) android.util.Log.w("LectureOutput", "Could not delete work file");
    }

    static boolean isLocalDocument(Uri uri) {
        if (!"content".equals(uri.getScheme())) return false;
        return switch (String.valueOf(uri.getAuthority())) {
            case "com.android.externalstorage.documents", "com.android.providers.media.documents",
                    "com.android.providers.downloads.documents", "media" -> true;
            default -> false;
        };
    }

    static long free(Context context) {
        return new StatFs(context.getNoBackupFilesDir().getAbsolutePath()).getAvailableBytes();
    }

    static boolean audioOnly(QueueStore.Job job) {
        return job.spec().mode == JobSpec.Mode.AUDIO;
    }

    static String mime(boolean audioOnly) {
        return audioOnly ? "audio/mp4" : "video/mp4";
    }

    static String name(QueueStore.Job job) {
        String ext = audioOnly(job) ? ".m4a" : ".mp4";
        String custom = job.spec().name.trim();
        String base = custom.isEmpty() ? job.source().name() : custom;
        if (custom.isEmpty()) {
            int dot = base.lastIndexOf('.');
            if (dot > 0) base = base.substring(0, dot);
        } else if (base.toLowerCase(java.util.Locale.ROOT).endsWith(ext)) {
            base = base.substring(0, base.length() - ext.length());
        }
        base = base.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").trim().replaceFirst("^\\.+", "");
        if (base.isEmpty()) base = "lecture";
        int codepoints = base.codePointCount(0, base.length());
        if (codepoints > 48) base = base.substring(0, base.offsetByCodePoints(0, 48));
        String rendition = job.spec().rendition.equals(Rendition.ORIGINAL.label) ? "" : job.spec().rendition;
        if (!rendition.isEmpty()) return base + "-" + rendition + ext;
        return base + (custom.isEmpty() ? "-compressed" : "") + ext;
    }

    static Uri create(Context context, QueueStore.Job job) throws IOException {
        ContentResolver resolver = context.getContentResolver();
        String name = name(job);
        String destination = job.spec().destination;
        Uri created;
        if (destination.isEmpty()) {
            boolean audio = audioOnly(job);
            ContentValues row = new ContentValues();
            row.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            row.put(MediaStore.MediaColumns.MIME_TYPE, mime(audio));
            row.put(MediaStore.MediaColumns.RELATIVE_PATH,
                    (audio ? Environment.DIRECTORY_MUSIC : Environment.DIRECTORY_MOVIES) + "/" + SUBFOLDER);
            row.put(MediaStore.MediaColumns.IS_PENDING, 1);
            created = resolver.insert(audio
                    ? MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                    : MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), row);
        } else {
            Uri tree = Uri.parse(destination);
            String id = DocumentsContract.getTreeDocumentId(tree);
            Uri directory = DocumentsContract.buildDocumentUriUsingTree(tree, id);
            created = DocumentsContract.createDocument(resolver, directory, mime(audioOnly(job)),
                    uniqueDocumentName(resolver, tree, id, name));
        }
        if (created == null) throw new IOException("Output could not be created");
        if (created.toString().equals(job.input())) throw new IOException("Output URI matches input");
        return created;
    }

    private static String uniqueDocumentName(ContentResolver resolver, Uri tree, String id, String name)
            throws IOException {
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id);
        var names = new java.util.HashSet<String>();
        try (Cursor list = resolver.query(children,
                new String[]{DocumentsContract.Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
            if (list == null) throw new IOException("Output folder could not be read");
            while (list.moveToNext()) {
                String entry = list.getString(0);
                if (entry != null) names.add(entry.toLowerCase(java.util.Locale.ROOT));
            }
        }
        if (!names.contains(name.toLowerCase(java.util.Locale.ROOT))) return name;
        int extension = name.lastIndexOf('.');
        int suffix = 2;
        String candidate;
        do {
            candidate = name.substring(0, extension) + " (" + suffix++ + ")" + name.substring(extension);
        } while (names.contains(candidate.toLowerCase(java.util.Locale.ROOT)));
        return candidate;
    }

    static boolean sameVolume(String destination) {
        return destination.isEmpty() || DocumentsContract.getTreeDocumentId(Uri.parse(destination))
                .startsWith("primary:");
    }

    static void copy(Context context, File staging, Uri uri, Checkpoint checkpoint,
                     IntConsumer progress) throws IOException {
        long size = staging.length();
        ParcelFileDescriptor descriptor = context.getContentResolver().openFileDescriptor(uri, "w");
        if (descriptor == null) throw new IOException("Destination could not be opened");
        try (var output = new ParcelFileDescriptor.AutoCloseOutputStream(descriptor);
             var input = new FileInputStream(staging)) {
            byte[] buffer = new byte[256 * 1024];
            long nextCheck = 0;
            long written = 0;
            int percent = -1;
            int count;
            while ((count = input.read(buffer)) != -1) {
                long now = SystemClock.elapsedRealtime();
                if (now >= nextCheck) {
                    checkpoint.check();
                    nextCheck = now + 200;
                }
                output.write(buffer, 0, count);
                written += count;
                int next = (int) (100.0 * written / size);
                if (percent != next) {
                    progress.accept(next);
                    percent = next;
                }
            }
            output.flush();
            output.getFD().sync();
            if (written != size) throw new IOException("Incomplete output");
        }
        try (var readBack = context.getContentResolver().openFileDescriptor(uri, "r")) {
            if (readBack == null) throw new IOException("Saved output could not be reopened");
            long actual = readBack.getStatSize();
            if (actual >= 0 && actual != size) throw new IOException("Saved output size mismatch");
        }
    }

    /**
     * Identifies a file this app created, so that nothing else is ever deleted. Files in a chosen
     * folder are known by name (and size and date once finished), because device and inode numbers
     * of removable storage change after a restart.
     */
    static String fingerprint(Context context, Uri uri, boolean version) throws IOException {
        if (DocumentsContract.isDocumentUri(context, uri)) {
            String[] columns = {DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_SIZE, DocumentsContract.Document.COLUMN_LAST_MODIFIED};
            try (Cursor row = context.getContentResolver().query(uri, columns, null, null, null)) {
                if (row == null || !row.moveToFirst() || row.getString(0) == null) {
                    throw new IOException("File identity unavailable");
                }
                return version ? row.getString(0) + "/" + row.getLong(1) + "/" + row.getLong(2)
                        : row.getString(0);
            } catch (RuntimeException error) {
                throw new IOException("File identity unavailable", error);
            }
        }
        try (var fd = context.getContentResolver().openFileDescriptor(uri, "r")) {
            if (fd == null) throw new IOException("File identity unavailable");
            var stat = Os.fstat(fd.getFileDescriptor());
            String identity = stat.st_dev + "/" + stat.st_ino;
            return version ? identity + "/" + stat.st_size + "/" + stat.st_mtime : identity;
        } catch (android.system.ErrnoException error) {
            throw new IOException("File identity unavailable", error);
        }
    }

    static boolean deleteOwned(Context context, String raw, String fingerprint, boolean version) {
        if (raw.isEmpty()) return true;
        Uri uri = Uri.parse(raw);
        if (DocumentsContract.isDocumentUri(context, uri)) {
            if (fingerprint.isEmpty()) return false;
            try {
                if (!fingerprint.equals(fingerprint(context, uri, version))) return false;
            } catch (IOException | RuntimeException error) {
                // Gone already if its folder still answers; an ejected drive does not.
                return folderReadable(context, uri);
            }
        }
        return delete(context, raw);
    }

    private static boolean folderReadable(Context context, Uri document) {
        try {
            Uri folder = DocumentsContract.buildDocumentUriUsingTree(document,
                    DocumentsContract.getTreeDocumentId(document));
            try (Cursor row = context.getContentResolver().query(folder,
                    new String[]{DocumentsContract.Document.COLUMN_DOCUMENT_ID}, null, null, null)) {
                return row != null && row.moveToFirst();
            }
        } catch (RuntimeException error) {
            return false;
        }
    }

    static void publish(Context context, QueueStore.Job job, Uri uri) throws IOException {
        if (!job.spec().destination.isEmpty()) return;
        ContentValues ready = new ContentValues();
        ready.put(MediaStore.MediaColumns.IS_PENDING, 0);
        if (context.getContentResolver().update(uri, ready, null, null) != 1) {
            throw new IOException("MediaStore could not publish the export");
        }
    }

    static boolean delete(Context context, String raw) {
        if (raw.isEmpty()) return true;
        Uri uri = Uri.parse(raw);
        try {
            var resolver = context.getContentResolver();
            if (DocumentsContract.isDocumentUri(context, uri)) {
                return DocumentsContract.deleteDocument(resolver, uri) || missing(context, uri);
            }
            return resolver.delete(uri, null, null) == 1 || missing(context, uri);
        } catch (java.io.FileNotFoundException gone) {
            return true;
        } catch (RuntimeException error) {
            return false;
        }
    }

    static boolean missing(Context context, Uri uri) {
        try (var descriptor = context.getContentResolver().openFileDescriptor(uri, "r")) {
            return descriptor == null;
        } catch (java.io.FileNotFoundException error) {
            return true;
        } catch (IOException | RuntimeException error) {
            return false;
        }
    }

    static String displayName(Context context, Uri uri, String fallback) {
        try (Cursor cursor = context.getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME},
                null, null, null)) {
            return cursor != null && cursor.moveToFirst() && cursor.getString(0) != null
                    ? cursor.getString(0) : fallback;
        } catch (RuntimeException ignored) {
            return fallback;
        }
    }
}
