package org.lecturecompressor.engine;

import java.io.IOException;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;

/** Cancellation and pausing shared between the UI, the thermal watcher and the encoder. */
public final class Control {
    /** Independent reasons to hold the work; it runs only when none is set. */
    public enum Hold { USER, HEAT, BATTERY }

    public static final class Cancelled extends IOException {
        public Cancelled() { super("cancelled"); }
    }

    private final List<Ffmpeg.Child> children = new ArrayList<>();
    private final EnumSet<Hold> holds = EnumSet.noneOf(Hold.class);
    private boolean cancelled;

    public synchronized void cancel() {
        cancelled = true;
        for (var child : children) {
            child.resume();
            child.kill();
        }
        notifyAll();
    }

    public synchronized boolean cancelled() { return cancelled; }

    public synchronized void hold(Hold reason, boolean on) {
        boolean before = !holds.isEmpty();
        if (on) holds.add(reason);
        else holds.remove(reason);
        boolean after = !holds.isEmpty();
        if (before != after && !cancelled) {
            for (var child : children) {
                if (after) child.suspend();
                else child.resume();
            }
        }
        notifyAll();
    }

    public synchronized EnumSet<Hold> holds() { return EnumSet.copyOf(holds); }

    /** Throws when cancelled and blocks while held. */
    public synchronized void check() throws IOException {
        while (!cancelled && !holds.isEmpty()) {
            try {
                wait();
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                throw new Cancelled();
            }
        }
        if (cancelled) throw new Cancelled();
    }

    synchronized void attach(Ffmpeg.Child child) {
        children.add(child);
        if (cancelled) child.kill();
        else if (!holds.isEmpty()) child.suspend();
    }

    synchronized void detach(Ffmpeg.Child child) { children.remove(child); }
}
