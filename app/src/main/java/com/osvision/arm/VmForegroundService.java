package com.osvision.arm;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

import com.vectras.fusion.VmLauncher;

import java.io.File;

public final class VmForegroundService extends Service implements VmLauncher.Listener {
    public static final String ACTION_SOFT_RESET = "com.osvision.arm.ACTION_SOFT_RESET";
    public static final String ACTION_POWER_OFF = "com.osvision.arm.ACTION_POWER_OFF";

    private static final String CHANNEL_ID = "fusion_vm_runtime";
    private static final int NOTIFICATION_ID = 7001;
    private static final int MAX_LOG_CHARS = 64000;

    public interface UiCallback {
        void onStateSnapshot(
                String status,
                String telemetry,
                String logs,
                File socket,
                Process process,
                VmLauncher.StallReport stall);

        void onStatus(String status);

        void onLog(String line);

        void onConsole(File socket, Process process);

        void onTelemetry(String summary);

        void onStallDetected(VmLauncher.StallReport report);

        void onStallCleared();
    }

    public final class LocalBinder extends Binder {
        public VmForegroundService service() {
            return VmForegroundService.this;
        }
    }

    private final IBinder binder = new LocalBinder();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final StringBuilder logBuffer = new StringBuilder();

    private VmLauncher launcher;
    private PowerManager.WakeLock wakeLock;
    private UiCallback ui;

    private String currentStatus = "Powered off";
    private String currentTelemetry = "";
    private String activeVmName = "ARM64 Workstation";
    private File activeSocket;
    private Process activeProcess;
    private VmLauncher.StallReport pendingStall;
    private boolean foregroundActive;

    @Override
    public void onCreate() {
        super.onCreate();
        createChannel();
        launcher = new VmLauncher(this, this);
        PowerManager pm = getSystemService(PowerManager.class);
        if (pm != null) {
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OSVisionFusion:VmRuntime");
            wakeLock.setReferenceCounted(false);
        }
        currentTelemetry = launcher.hostMemorySnapshot();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && intent.getAction() != null) {
            if (ACTION_SOFT_RESET.equals(intent.getAction())) {
                launcher.command("system_reset");
            } else if (ACTION_POWER_OFF.equals(intent.getAction())) {
                launcher.stop();
            }
        }
        return START_NOT_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return binder;
    }

    public void attachUi(UiCallback callback) {
        ui = callback;
        if (callback == null) return;
        File liveSocket = (activeProcess != null && activeProcess.isAlive()) ? activeSocket : null;
        Process liveProcess = (activeProcess != null && activeProcess.isAlive()) ? activeProcess : null;
        String snapshotLogs;
        synchronized (logBuffer) {
            snapshotLogs = logBuffer.toString();
        }
        callback.onStateSnapshot(
                currentStatus,
                currentTelemetry.isEmpty() ? launcher.hostMemorySnapshot() : currentTelemetry,
                snapshotLogs,
                liveSocket,
                liveProcess,
                pendingStall);
    }

    public void detachUi(UiCallback callback) {
        if (ui == callback) ui = null;
    }

    public boolean busy() {
        return launcher.busy();
    }

    public boolean isRunning() {
        return launcher.isRunning();
    }

    public String hostMemorySnapshot() {
        return launcher.hostMemorySnapshot();
    }

    public boolean hasAlternativeFirmwareAsset(String vmId) {
        return launcher.hasAlternativeFirmwareAsset(vmId);
    }

    public boolean hasCustomFirmwarePair(String vmId) {
        return launcher.hasCustomFirmwarePair(vmId);
    }

    public boolean hasSystemDisk(String vmId) {
        return launcher.hasSystemDisk(vmId);
    }

    public boolean hasInstallerIso(String vmId) {
        return launcher.hasInstallerIso(vmId);
    }

    public void clearLogs() {
        synchronized (logBuffer) {
            logBuffer.setLength(0);
        }
    }

    public void startVm(
            String vmId,
            String vmName,
            VmLauncher.Boot boot,
            int memoryMiB,
            int cores,
            boolean adaptiveMemory,
            boolean fileBackedRam,
            boolean tunedTcg,
            boolean virtioDisk,
            VmLauncher.FirmwareProfile firmwareProfile,
            int stallTimeoutSeconds) {
        if (launcher.busy()) return;
        activeVmName = vmName;
        clearLogs();
        pendingStall = null;
        promoteForeground("Starting " + vmName + "…");
        acquireWakeLock();
        launcher.start(
                vmId, boot, memoryMiB, cores, adaptiveMemory, fileBackedRam, tunedTcg,
                virtioDisk, firmwareProfile, stallTimeoutSeconds);
    }

    public void importIso(String vmId, String vmName, Uri uri, boolean driverMedia) {
        if (launcher.busy()) return;
        activeVmName = vmName;
        promoteForeground(driverMedia ? "Importing VirtIO driver ISO…" : "Importing installer ISO…");
        launcher.importIso(vmId, uri, driverMedia);
    }

    public void importCustomFirmwarePair(String vmId, String vmName, Uri codeUri, Uri varsUri) {
        if (launcher.busy()) return;
        activeVmName = vmName;
        promoteForeground("Validating UEFI CODE + VARS pair…");
        launcher.importCustomFirmwarePair(vmId, codeUri, varsUri);
    }

    public void resetFirmware(String vmId, VmLauncher.FirmwareProfile profile) {
        launcher.resetFirmware(vmId, profile);
    }

    public void command(String command) {
        launcher.command(command);
    }

    public void guestMemory(Integer targetMiB) {
        launcher.guestMemory(targetMiB);
    }

    public void snoozeStallAlert() {
        pendingStall = null;
        launcher.snoozeStallAlert();
        updateNotification(currentStatus);
    }

    public void stopVm() {
        launcher.stop();
    }

    @Override
    public void status(String text) {
        main.post(
                () -> {
                    currentStatus = text;
                    if ("Powered off".equals(text)) {
                        activeSocket = null;
                        activeProcess = null;
                        pendingStall = null;
                        releaseWakeLock();
                        demoteForeground();
                    } else if (foregroundActive) {
                        updateNotification(text);
                    }
                    if (ui != null) ui.onStatus(text);
                });
    }

    @Override
    public void log(String text) {
        synchronized (logBuffer) {
            logBuffer.append(text).append('\n');
            if (logBuffer.length() > MAX_LOG_CHARS) {
                logBuffer.delete(0, logBuffer.length() - MAX_LOG_CHARS);
            }
        }
        main.post(
                () -> {
                    if (ui != null) ui.onLog(text);
                });
    }

    @Override
    public void console(File socket, Process process) {
        main.post(
                () -> {
                    activeSocket = socket;
                    activeProcess = process;
                    if (ui != null) ui.onConsole(socket, process);
                });
    }

    @Override
    public void telemetry(String summary) {
        main.post(
                () -> {
                    currentTelemetry = summary;
                    if (ui != null) ui.onTelemetry(summary);
                });
    }

    @Override
    public void stallDetected(VmLauncher.StallReport report) {
        main.post(
                () -> {
                    pendingStall = report;
                    if (foregroundActive) {
                        updateNotification(
                                "Guest idle/unresponsive ("
                                        + report.idleSeconds
                                        + "s) — open to confirm");
                    }
                    if (ui != null) ui.onStallDetected(report);
                });
    }

    @Override
    public void stallCleared() {
        main.post(
                () -> {
                    pendingStall = null;
                    if (foregroundActive) updateNotification(currentStatus);
                    if (ui != null) ui.onStallCleared();
                });
    }

    private void promoteForeground(String text) {
        startService(new Intent(this, VmForegroundService.class));
        Notification notification = buildNotification(text);
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(
                    NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
        foregroundActive = true;
    }

    private void updateNotification(String text) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) nm.notify(NOTIFICATION_ID, buildNotification(text));
    }

    private void demoteForeground() {
        if (!foregroundActive) return;
        foregroundActive = false;
        stopForeground(STOP_FOREGROUND_REMOVE);
        if (ui == null) stopSelf();
    }

    private Notification buildNotification(String statusText) {
        Intent openIntent =
                new Intent(this, WorkspaceActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent openPending =
                PendingIntent.getActivity(
                        this,
                        0,
                        openIntent,
                        PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        PendingIntent resetPending =
                PendingIntent.getService(
                        this,
                        1,
                        new Intent(this, VmForegroundService.class).setAction(ACTION_SOFT_RESET),
                        PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        PendingIntent stopPending =
                PendingIntent.getService(
                        this,
                        2,
                        new Intent(this, VmForegroundService.class).setAction(ACTION_POWER_OFF),
                        PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        return new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle("OS Vision Fusion · " + activeVmName)
                .setContentText(statusText)
                .setContentIntent(openPending)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .addAction(
                        new Notification.Action.Builder(null, "Soft Reset", resetPending).build())
                .addAction(new Notification.Action.Builder(null, "Power Off", stopPending).build())
                .build();
    }

    private void createChannel() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm == null) return;
        NotificationChannel channel =
                new NotificationChannel(
                        CHANNEL_ID, "Virtual Machine Runtime", NotificationManager.IMPORTANCE_LOW);
        channel.setDescription("Keeps active ARM64 virtual machines running in the background.");
        nm.createNotificationChannel(channel);
    }

    private void acquireWakeLock() {
        if (wakeLock != null && !wakeLock.isHeld()) {
            wakeLock.acquire(4 * 60 * 60 * 1000L);
        }
    }

    private void releaseWakeLock() {
        if (wakeLock != null && wakeLock.isHeld()) {
            wakeLock.release();
        }
    }

    @Override
    public void onDestroy() {
        releaseWakeLock();
        if (launcher != null) launcher.close();
        super.onDestroy();
    }
}
