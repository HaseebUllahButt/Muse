package dev.player.updates;

import android.app.job.JobParameters;
import android.app.job.JobService;

/** Android schedules a small release check when the phone has internet access. */
public final class UpdateJob extends JobService {
    private JobParameters current;

    @Override public boolean onStartJob(JobParameters params) {
        current = params;
        Updates.check(getApplicationContext(), null, () -> {
            if (current == params) {
                current = null;
                jobFinished(params, false);
            }
        });
        return true;
    }

    @Override public boolean onStopJob(JobParameters params) {
        current = null;
        return true;
    }
}
