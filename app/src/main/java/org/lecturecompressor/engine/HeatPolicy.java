package org.lecturecompressor.engine;

/**
 * When heat should pause the work. Warm and hot phones keep working with a warning; only the
 * system's critical level pauses, unless the user asked to stop early. Pressing "continue" below
 * the critical level is respected until the phone has cooled, so the job does not stop again at
 * once.
 *
 * <p>Levels are Android's {@code PowerManager.THERMAL_STATUS_*} values.
 */
public final class HeatPolicy {
    public static final int MODERATE = 2;
    public static final int SEVERE = 3;
    public static final int CRITICAL = 4;

    private boolean holding;
    private boolean overridden;
    private int status;

    /**
     * @param stopEarly  pause already at the severe level
     * @param autoResume continue by itself once the phone has cooled to moderate
     * @return whether the work should be paused for heat
     */
    public synchronized boolean update(int now, boolean stopEarly, boolean autoResume) {
        status = now;
        if (now <= MODERATE) overridden = false;
        if (now >= CRITICAL) {
            holding = true;
            overridden = false;
        } else if (stopEarly && now >= SEVERE && !overridden) {
            holding = true;
        } else if (holding && autoResume && now <= MODERATE) {
            holding = false;
        }
        return holding;
    }

    /** The user chose to continue. Refused while the phone is still at a critical level. */
    public synchronized boolean proceed() {
        if (status >= CRITICAL) return false;
        holding = false;
        if (status >= SEVERE) overridden = true;
        return true;
    }

    public synchronized boolean holding() { return holding; }

    public synchronized int status() { return status; }
}
