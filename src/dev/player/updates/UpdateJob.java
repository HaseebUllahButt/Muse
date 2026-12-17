package dev.player.updates;

import android.app.job.JobParameters;
import android.app.job.JobService;

/** The daily check and a Wi-Fi download can run at the same time. */
public final class UpdateJob extends JobService {
    private JobParameters current;
    private volatile JobParameters download, install;

    @Override public boolean onStartJob(JobParameters params) {
        if (params.getJobId() == Install.ID) {
            install = params;
            Updates.installIdle(getApplicationContext(), () -> install == params, retry -> {
                if (install == params) {
                    install = null;
                    jobFinished(params, retry);
                }
            });
        } else if (params.getJobId() == Updates.DOWNLOAD_ID) {
            download = params;
            Updates.download(getApplicationContext(), android.os.Build.VERSION.SDK_INT >= 28 ? params.getNetwork() : null, () -> download == params, retry -> {
                if (download == params) {
                    download = null;
                    jobFinished(params, retry);
                }
            });
        } else {
            current = params;
            Updates.check(getApplicationContext(), null, () -> {
                if (current == params) {
                    current = null;
                    jobFinished(params, false);
                }
            });
        }
        return true;
    }

    @Override public boolean onStopJob(JobParameters params) {
        if (download == params) download = null;
        if (install == params) install = null;
        if (current == params) current = null;
        return true;
    }
}
