package org.lecturecompressor;

/** fork/exec of the bundled ffmpeg with the source descriptor inherited (native/jni/spawn.c). */
final class NativeProcess {
    static {
        System.loadLibrary("spawn");
    }

    private NativeProcess() {}

    /** Returns {pid, stdout descriptor, stderr descriptor}, or null when the process cannot start. */
    static native int[] spawn(String[] arguments, int sourceDescriptor);

    static native int waitFor(int pid);
}
