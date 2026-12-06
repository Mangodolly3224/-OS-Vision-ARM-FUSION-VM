package com.vectras.fusion;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Tracks internal snapshots of both writable Windows drives through QMP job completion. */
final class FusionSnapshotManager {
    private final File manifest;
    private final QmpController monitor;
    private final List<String> argv;
    private final File engine;
    private final File firmware;

    FusionSnapshotManager(
            File profile, QmpController monitor, List<String> argv, File engine, File firmware) {
        manifest = new File(profile, "windows-snapshot.meta");
        this.monitor = monitor;
        this.argv = new ArrayList<>(argv);
        this.engine = engine;
        this.firmware = firmware;
    }

    String compatibleTag() throws IOException {
        SnapshotManifest previous = SnapshotManifest.read(manifest);
        return previous != null && previous.fingerprint.equals(fingerprint()) ? previous.tag : null;
    }

    String save() throws Exception {
        SnapshotManifest previous = SnapshotManifest.read(manifest);
        String fingerprint = fingerprint();
        String tag = "fusion-" + UUID.randomUUID();
        snapshotJob("snapshot-save", tag);
        new SnapshotManifest(tag, fingerprint, Instant.now()).write(manifest);
        if (previous != null) {
            try {
                snapshotJob("snapshot-delete", previous.tag);
            } catch (Exception error) {
                android.util.Log.w("FusionSnapshot", "Cleanup of previous snapshot failed", error);
            }
        }
        return tag;
    }

    void restore(String tag) throws Exception {
        snapshotJob("snapshot-load", tag);
    }

    private String fingerprint() throws IOException {
        return SnapshotManifest.fingerprint(argv, engine, firmware);
    }

    private void snapshotJob(String command, String tag) throws Exception {
        String id = "fusion-job-" + UUID.randomUUID();
        JSONObject args =
                new JSONObject()
                        .put("job-id", id)
                        .put("tag", tag)
                        .put(
                                "devices",
                                new JSONArray()
                                        .put(Windows11ArmPreset.DISK_NODE)
                                        .put(Windows11ArmPreset.VARS_NODE));
        if (!"snapshot-delete".equals(command)) args.put("vmstate", Windows11ArmPreset.DISK_NODE);
        monitor.execute(command, args);
        long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(5);
        while (System.nanoTime() < deadline) {
            JSONArray jobs = monitor.execute("query-jobs").getJSONArray("return");
            for (int i = 0; i < jobs.length(); i++) {
                JSONObject job = jobs.getJSONObject(i);
                if (id.equals(job.optString("id")) && "concluded".equals(job.optString("status"))) {
                    monitor.execute("job-dismiss", new JSONObject().put("id", id));
                    if (job.has("error")) throw new IOException(job.getString("error"));
                    return;
                }
            }
            Thread.sleep(200);
        }
        throw new IOException("QEMU snapshot job did not finish within five minutes");
    }
}
