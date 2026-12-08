package org.lecturecompressor;

import android.app.Application;

public final class LectureApplication extends Application {
    QueueStore queue;

    @Override public void onCreate() {
        super.onCreate();
        queue = new QueueStore(this);
        new Thread(() -> {
            try {
                CompressionService.recover(this, queue);
            } catch (java.io.IOException error) {
                android.util.Log.e("LectureQueue", "Recovery could not be saved", error);
            }
        }, "LectureRecovery").start();
    }
}
