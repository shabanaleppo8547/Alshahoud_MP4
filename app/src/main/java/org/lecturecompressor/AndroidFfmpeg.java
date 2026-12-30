package org.lecturecompressor;

import android.content.Context;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.util.Log;

import org.lecturecompressor.engine.Ffmpeg;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Runs libffmpeg.so (an ffmpeg executable packaged as a native library, the only place Android
 * lets an app execute code from) with the chosen video on descriptor 3.
 */
final class AndroidFfmpeg extends Ffmpeg {
    private final Context context;
    private final Uri source;

    AndroidFfmpeg(Context context, Uri source) {
        this.context = context.getApplicationContext();
        this.source = source;
    }

    static String binary(Context context) {
        return new File(context.getApplicationInfo().nativeLibraryDir, "libffmpeg.so").getPath();
    }

    @Override protected Child spawn(List<String> arguments) throws IOException {
        var command = new ArrayList<String>();
        command.add(binary(context));
        boolean needsSource = false;
        for (int i = 0; i < arguments.size(); i++) {
            String argument = arguments.get(i);
            if (argument.equals("-i") && i + 1 < arguments.size() && arguments.get(i + 1).equals(SOURCE)) {
                command.add("-fd");
                command.add("3");
                command.add("-i");
                command.add("fd:");
                needsSource = true;
                i++;
            } else {
                command.add(argument);
            }
        }
        // Each process gets its own open file description, so read positions never interfere.
        try (ParcelFileDescriptor input = needsSource
                ? context.getContentResolver().openFileDescriptor(source, "r") : null) {
            if (needsSource && input == null) throw new IOException("Source unavailable");
            int[] started = NativeProcess.spawn(command.toArray(new String[0]),
                    input == null ? -1 : input.getFd());
            if (started == null) throw new IOException("The encoder could not be started");
            return new Process_(started[0], ParcelFileDescriptor.adoptFd(started[1]),
                    ParcelFileDescriptor.adoptFd(started[2]));
        } catch (RuntimeException error) {
            throw new IOException("Source unavailable", error);
        }
    }

    private static final class Process_ implements Child {
        private final int pid;
        private final InputStream out;
        private final InputStream err;
        private boolean ended;
        private int exit;

        Process_(int pid, ParcelFileDescriptor out, ParcelFileDescriptor err) {
            this.pid = pid;
            this.out = new ParcelFileDescriptor.AutoCloseInputStream(out);
            this.err = new ParcelFileDescriptor.AutoCloseInputStream(err);
        }

        @Override public InputStream stdout() { return out; }
        @Override public InputStream stderr() { return err; }

        @Override public synchronized int await() {
            if (!ended) {
                exit = NativeProcess.waitFor(pid);
                ended = true;
            }
            return exit;
        }

        // Not synchronized: a signal must reach the child while another thread waits for it.
        @Override public boolean alive() {
            if (ended) return false;
            try {
                Os.kill(pid, 0);
                return true;
            } catch (ErrnoException gone) {
                return false;
            }
        }

        @Override public void suspend() { signal(OsConstants.SIGSTOP); }
        @Override public void resume() { signal(OsConstants.SIGCONT); }
        @Override public void kill() { signal(OsConstants.SIGKILL); }

        private void signal(int signal) {
            if (ended) return;
            try {
                Os.kill(pid, signal);
            } catch (ErrnoException error) {
                Log.d("LectureFfmpeg", "Process already gone");
            }
        }

        @Override protected void finalize() throws Throwable {
            try {
                if (!ended) {
                    kill();
                    await();
                }
                out.close();
                err.close();
            } finally {
                super.finalize();
            }
        }
    }
}
