package org.lecturecompressor.engine;

/**
 * Bitrate for the phone's own video encoder. The aim is a fifth of the original's size, but never
 * below what fine writing needs at that picture size and frame rate.
 *
 * @param videoBps     requested video bitrate
 * @param floorBps     the least that keeps fine writing readable
 * @param bytes        expected size of the finished file
 * @param floorBytes   size of the finished file at {@code floorBps}
 * @param raised       the asked size was too small, so the floor was used instead
 * @param degrades     the asked size is below the floor and was kept because the user chose it
 * @param notWorth     the source is already so compact that encoding it again saves next to nothing
 */
public record HardwarePlan(int videoBps, int floorBps, long bytes, long floorBytes, boolean raised,
                           boolean degrades, boolean notWorth) {

    /** Share of the original that the automatic choice aims for. */
    public static final double AUTO_SHARE = 0.20;

    private static final double FULL_HD = 1920.0 * 1080.0;

    public static int floorBps(int width, int height, double fps, boolean hevc) {
        double area = Math.pow(width * (double) height / FULL_HD, 0.75);
        double rate = Math.sqrt(Math.max(15, fps > 0 ? fps : 30) / 30);
        return (int) Math.round((hevc ? 1_100_000 : 1_700_000) * area * rate);
    }

    /**
     * @param sourceBytes    size of the kept part of the original
     * @param sourceVideoBps bitrate of the original picture, or 0 when unknown
     * @param audioBytes     size the sound will take
     * @param targetBytes    size the user asked for, or 0 to choose automatically
     */
    public static HardwarePlan of(int width, int height, double fps, boolean hevc, double seconds,
                                  long sourceBytes, long sourceVideoBps, long audioBytes, long targetBytes) {
        double length = Math.max(0.5, seconds);
        int floor = floorBps(width, height, fps, hevc);
        long wanted = targetBytes > 0 ? targetBytes : Math.round(sourceBytes * AUTO_SHARE);
        double goal = (wanted * 0.97 - audioBytes) * 8 / length;
        double bps;
        boolean raised = false;
        boolean degrades = false;
        if (targetBytes > 0) {
            bps = Math.max(goal, 150_000);
            degrades = goal < floor * 0.92;
        } else {
            raised = goal < floor;
            bps = Math.max(goal, floor);
            // A very short, very heavy source must not turn into a needlessly large file.
            bps = Math.min(bps, floor * 6.0);
        }
        if (sourceVideoBps > 0) bps = Math.min(bps, sourceVideoBps * 0.85);
        bps = Math.max(150_000, Math.min(bps, 80_000_000));
        long bytes = size(bps, length, audioBytes);
        long floorBytes = size(floor, length, audioBytes);
        boolean notWorth = targetBytes == 0 && sourceBytes > 0 && bytes >= sourceBytes * 0.80;
        return new HardwarePlan((int) Math.round(bps), floor, bytes, floorBytes, raised, degrades, notWorth);
    }

    private static long size(double videoBps, double seconds, long audioBytes) {
        return Math.round((videoBps * seconds / 8 + audioBytes) * 1.01);
    }
}
