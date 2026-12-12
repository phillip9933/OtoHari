package app.droppedneedle.mobile;

import android.app.job.JobParameters;
import android.app.job.JobService;
import android.net.Network;
import androidx.annotation.RequiresApi;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import okhttp3.OkHttpClient;

/** Android 14+ can run a user-initiated transfer outside regular job quotas. */
@RequiresApi(34)
public final class ManualDownloadJob extends JobService {
    static volatile int runningId = -1;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private record Entry(JobParameters parameters, ManualDownloads.Run run) {}
    // JobService callbacks are serialized on the main thread. Reserve the
    // active ID before the worker starts and until JobScheduler is notified.
    private final Map<Integer, Entry> runs = new LinkedHashMap<>();

    @Override public boolean onStartJob(JobParameters parameters) {
        String owner = parameters.getExtras().getString(ManualDownloadScheduler.OWNER);
        if (owner == null) return false;
        ManualDownloads.Run run = new ManualDownloads.Run(owner);
        runs.put(parameters.getJobId(), new Entry(parameters, run));
        if (parameters.isUserInitiatedJob()) notify(parameters, owner, 0, 0);
        if (runs.size() == 1) startNext();
        return true;
    }

    private void startNext() {
        if (runs.isEmpty()) { runningId = -1; return; }
        Entry entry = runs.values().iterator().next();
        JobParameters parameters = entry.parameters();
        ManualDownloads.Run run = entry.run();
        String owner = run.owner;
        runningId = parameters.getJobId();
        worker.execute(() -> {
            Network network = parameters.getNetwork();
            OkHttpClient http = network == null ? ManualDownloads.HTTP : ManualDownloads.HTTP.newBuilder()
                    .socketFactory(network.getSocketFactory()).dns(name -> Arrays.asList(network.getAllByName(name))).build();
            boolean retry = ManualDownloads.get(this).drain(run, http, (done,total) -> {
                if (!run.stopped && parameters.isUserInitiatedJob()) notify(parameters, owner, done, total);
            });
            getMainExecutor().execute(() -> {
                if (!runs.remove(parameters.getJobId(), entry)) return;
                jobFinished(parameters, retry);
                startNext();
            });
        });
    }
    private void notify(JobParameters parameters, String owner, int done, int total) {
        setNotification(parameters, ManualDownloadScheduler.NOTIFICATION,
                ManualDownloadScheduler.notification(this, owner, done, total), JOB_END_NOTIFICATION_POLICY_REMOVE);
    }
    @Override public boolean onStopJob(JobParameters parameters) {
        Entry entry = runs.remove(parameters.getJobId());
        if (entry != null) {
            entry.run().stop();
            if (runningId == parameters.getJobId()) startNext();
        }
        return parameters.getStopReason() != JobParameters.STOP_REASON_CANCELLED_BY_APP
                && parameters.getStopReason() != JobParameters.STOP_REASON_USER;
    }
    @Override public void onDestroy() {
        for (Entry entry : runs.values()) entry.run().stop();
        runs.clear();
        runningId = -1;
        worker.shutdown();
        super.onDestroy();
    }
}
