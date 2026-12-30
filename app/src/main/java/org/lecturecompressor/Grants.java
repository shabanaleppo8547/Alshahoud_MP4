package org.lecturecompressor;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;

import java.util.HashSet;
import java.util.List;

/** Lasting access to picked videos and the chosen output folder. Android allows a limited number. */
final class Grants {
    private static final String FOLDER = "destination";
    private static final int WRITE = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;

    private Grants() {}

    static boolean take(Context context, Uri uri) {
        try {
            context.getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            return true;
        } catch (SecurityException refused) {
            return false;
        }
    }

    /** The folder new files go to: a tree the app may still write to, or empty for the default. */
    static String folder(Context context) {
        String saved = UiLocale.preferences(context).getString(FOLDER, "");
        for (var grant : context.getContentResolver().getPersistedUriPermissions()) {
            if (grant.isWritePermission() && grant.getUri().toString().equals(saved)) return saved;
        }
        return "";
    }

    static void rememberFolder(Context context, Uri tree) {
        context.getContentResolver().takePersistableUriPermission(tree, WRITE);
        UiLocale.preferences(context).edit().putString(FOLDER, tree.toString()).apply();
    }

    static void useDefaultFolder(Context context) {
        UiLocale.preferences(context).edit().remove(FOLDER).apply();
    }

    /** Gives back access to files that no job or setting needs any more. */
    static void releaseUnused(Context context, List<QueueStore.Job> jobs) {
        var needed = new HashSet<String>();
        needed.add(folder(context));
        for (var job : jobs) {
            needed.add(job.input());
            needed.add(job.spec().destination);
        }
        var resolver = context.getContentResolver();
        for (var grant : resolver.getPersistedUriPermissions()) {
            if (needed.contains(grant.getUri().toString())) continue;
            int flags = (grant.isReadPermission() ? Intent.FLAG_GRANT_READ_URI_PERMISSION : 0)
                    | (grant.isWritePermission() ? Intent.FLAG_GRANT_WRITE_URI_PERMISSION : 0);
            resolver.releasePersistableUriPermission(grant.getUri(), flags);
        }
    }
}
