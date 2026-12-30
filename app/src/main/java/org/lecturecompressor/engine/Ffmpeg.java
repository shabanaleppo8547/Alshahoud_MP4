package org.lecturecompressor.engine;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.List;
import java.util.function.Consumer;

/**
 * Runs the bundled ffmpeg executable. The Android implementation hands the source file to the
 * child as an inherited descriptor; the desktop one (tests, calibration) passes a plain path.
 */
public abstract class Ffmpeg {
    /** Placeholder for the source file in an argument list, used as {@code "-i", SOURCE}. */
    public static final String SOURCE = "{source}";

    /** A running child process. */
    public interface Child {
        InputStream stdout();
        InputStream stderr();
        int await() throws InterruptedException;
        boolean alive();
        /** SIGSTOP / SIGCONT: a real pause that keeps the encoder state. */
        void suspend();
        void resume();
        void kill();
    }

    protected abstract Child spawn(List<String> arguments) throws IOException;

    public static final class Failure extends IOException {
        public final int exitCode;
        public final String log;

        Failure(int exitCode, String log) {
            super("ffmpeg exited " + exitCode + ": " + lastLine(log));
            this.exitCode = exitCode;
            this.log = log;
        }

        private static String lastLine(String log) {
            String trimmed = log.trim();
            return trimmed.substring(trimmed.lastIndexOf('\n') + 1);
        }
    }

    /** One execution. stderr is drained on a side thread so the child can never block on it. */
    public static final class Run implements Closeable {
        private final Child child;
        private final Thread drain;
        private final ArrayDeque<String> log = new ArrayDeque<>();
        private final Control control;

        private Run(Child child, Control control, int logLines) {
            this.child = child;
            this.control = control;
            drain = new Thread(() -> {
                try (var reader = new BufferedReader(
                        new InputStreamReader(child.stderr(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        synchronized (log) {
                            log.add(line);
                            while (log.size() > logLines) log.removeFirst();
                        }
                    }
                } catch (IOException ignored) {
                    // The pipe closes when the child is killed.
                }
            }, "ffmpeg-stderr");
            drain.start();
            if (control != null) control.attach(child);
        }

        public InputStream stdout() { return child.stdout(); }

        public int await() throws IOException {
            try {
                int code = child.await();
                drain.join(3000);
                return code;
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                child.kill();
                throw new IOException("Interrupted", error);
            }
        }

        public String log() {
            synchronized (log) {
                return String.join("\n", log);
            }
        }

        /** Waits for success; a cancelled run is reported as {@link Control.Cancelled}. */
        public void require() throws IOException {
            int code = await();
            if (control != null) control.check();
            if (code != 0) throw new Failure(code, log());
        }

        @Override public void close() {
            if (control != null) control.detach(child);
            if (child.alive()) {
                child.kill();
                try {
                    child.await();
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    public final Run start(List<String> arguments, Control control) throws IOException {
        return start(arguments, control, 60);
    }

    public final Run start(List<String> arguments, Control control, int logLines) throws IOException {
        if (control != null) control.check();
        return new Run(spawn(arguments), control, logLines);
    }

    /** Runs to completion and returns stdout. */
    public final byte[] read(List<String> arguments, Control control) throws IOException {
        try (Run run = start(arguments, control)) {
            var out = new ByteArrayOutputStream();
            byte[] buffer = new byte[64 * 1024];
            int count;
            while ((count = run.stdout().read(buffer)) != -1) out.write(buffer, 0, count);
            run.require();
            return out.toByteArray();
        }
    }

    /** Runs to completion, handing every stdout line to the consumer. */
    public final void lines(List<String> arguments, Control control, Consumer<String> consumer)
            throws IOException {
        try (Run run = start(arguments, control);
             var reader = new BufferedReader(
                     new InputStreamReader(run.stdout(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) consumer.accept(line);
            run.require();
        }
    }

    public final void execute(List<String> arguments, Control control) throws IOException {
        lines(arguments, control, line -> {});
    }
}
