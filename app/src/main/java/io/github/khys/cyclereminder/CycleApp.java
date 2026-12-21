package io.github.khys.cyclereminder;

import android.app.Application;

/** Installs crash recording. Unsent crash records are sent on the
 * next launch (kind=crash); manual reports go via the 診断 card. */
public class CycleApp extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        final Thread.UncaughtExceptionHandler previous =
                Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            ReportLog.recordCrash(this, thread, error);
            if (previous != null) previous.uncaughtException(thread, error);
        });
        ReportLog.log(this, "app start");
    }
}
