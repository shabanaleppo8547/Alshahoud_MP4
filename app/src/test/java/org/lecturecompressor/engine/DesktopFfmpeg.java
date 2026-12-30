package org.lecturecompressor.engine;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/** Runs a desktop ffmpeg binary, for tests and calibration on a computer. */
public final class DesktopFfmpeg extends Ffmpeg {
    private final String binary;
    private final String source;

    public DesktopFfmpeg(String binary, String source) {
        this.binary = binary;
        this.source = source;
    }

    @Override protected Child spawn(List<String> arguments) throws IOException {
        var command = new ArrayList<String>();
        command.add(binary);
        for (var argument : arguments) command.add(argument.equals(SOURCE) ? source : argument);
        Process process = new ProcessBuilder(command).start();
        process.getOutputStream().close();
        return new Child() {
            @Override public InputStream stdout() { return process.getInputStream(); }
            @Override public InputStream stderr() { return process.getErrorStream(); }
            @Override public int await() throws InterruptedException { return process.waitFor(); }
            @Override public boolean alive() { return process.isAlive(); }
            @Override public void suspend() { signal("-STOP"); }
            @Override public void resume() { signal("-CONT"); }
            @Override public void kill() { process.destroyForcibly(); }
            private void signal(String name) {
                try {
                    // Process.pid() is not in the Android class library that tests compile against.
                    Object pid = Process.class.getMethod("pid").invoke(process);
                    new ProcessBuilder("kill", name, pid.toString()).start().waitFor();
                } catch (IOException | InterruptedException | ReflectiveOperationException error) {
                    throw new IllegalStateException(error);
                }
            }
        };
    }
}
