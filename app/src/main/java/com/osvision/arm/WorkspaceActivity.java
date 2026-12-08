package com.osvision.arm;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.text.InputType;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.vectras.fusion.FusionPolicy;
import com.vectras.fusion.VmLauncher;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.UUID;

public final class WorkspaceActivity extends Activity implements VmForegroundService.UiCallback {
    private static final int BG = 0xff111419;
    private static final int CHROME = 0xff1a1f27;
    private static final int PANEL = 0xff222833;
    private static final int TILE = 0xff2a3240;
    private static final int ACCENT = 0xff4cc9f0;
    private static final int OK_GREEN = 0xff52d69a;
    private static final int WARN_AMBER = 0xffe9a94a;
    private static final int WARN_BG = 0xff3b2c16;
    private static final int TEXT = 0xfff1f5f9;
    private static final int MUTED = 0xff9aa8b8;

    private static final int PICK_ISO = 11;
    private static final int PICK_FIRMWARE_CODE = 12;
    private static final int PICK_FIRMWARE_VARS = 13;
    private static final int REQ_NOTIF = 14;
    private static final int PICK_DRIVER_ISO = 15;

    private final StringBuilder diagnostics = new StringBuilder();
    private SharedPreferences settings;
    private VmForegroundService service;
    private boolean bound;

    private VncView console;
    private LinearLayout library;
    private LinearLayout stallBanner;
    private TextView stallSummary;
    private TextView title;
    private TextView statePill;
    private TextView hardware;
    private TextView telemetryBar;
    private TextView logs;
    private ScrollView logPanel;
    private String selected;
    private Uri pendingCustomCodeUri;
    private boolean disposed;

    private final ServiceConnection connection =
            new ServiceConnection() {
                @Override
                public void onServiceConnected(ComponentName name, IBinder binder) {
                    service = ((VmForegroundService.LocalBinder) binder).service();
                    bound = true;
                    service.attachUi(WorkspaceActivity.this);
                    refreshMachine();
                }

                @Override
                public void onServiceDisconnected(ComponentName name) {
                    bound = false;
                    service = null;
                }
            };

    @Override
    public void onCreate(Bundle saved) {
        super.onCreate(saved);
        settings = getSharedPreferences("machines", MODE_PRIVATE);
        selected = settings.getString("active", "default");
        console = new VncView(this, this::appendLogLine);
        buildWorkspace();
        requestNotificationPermissionIfNeeded();
    }

    @Override
    protected void onStart() {
        super.onStart();
        Intent intent = new Intent(this, VmForegroundService.class);
        bindService(intent, connection, BIND_AUTO_CREATE);
    }

    @Override
    protected void onStop() {
        if (bound && service != null) {
            service.detachUi(this);
            unbindService(connection);
            bound = false;
        }
        super.onStop();
    }

    private void requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF);
        }
    }

    private void buildWorkspace() {
        LinearLayout root = column();
        root.setBackgroundColor(BG);
        root.setPadding(dp(10), dp(6), dp(10), dp(6));
        root.setOnApplyWindowInsetsListener(
                (view, insets) -> {
                    if (Build.VERSION.SDK_INT >= 30) {
                        android.graphics.Insets safe =
                                insets.getInsets(
                                        WindowInsets.Type.systemBars()
                                                | WindowInsets.Type.displayCutout());
                        view.setPadding(
                                safe.left + dp(10),
                                safe.top + dp(6),
                                safe.right + dp(10),
                                safe.bottom + dp(6));
                        return WindowInsets.CONSUMED;
                    }
                    return insets;
                });
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);

        LinearLayout topChrome = column();
        topChrome.setBackground(back(CHROME, 10));
        topChrome.setPadding(dp(10), dp(6), dp(10), dp(6));
        LinearLayout.LayoutParams topParams = new LinearLayout.LayoutParams(-1, -2);
        topParams.bottomMargin = dp(8);
        root.addView(topChrome, topParams);

        LinearLayout titleRow = row();
        topChrome.addView(titleRow);
        title = label("OS Vision Computer 1.0", 18, TEXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        titleRow.addView(title, new LinearLayout.LayoutParams(0, dp(34), 1));

        statePill = label("Powered off", 12, OK_GREEN);
        statePill.setBackground(back(PANEL, 12));
        statePill.setPadding(dp(10), dp(4), dp(10), dp(4));
        titleRow.addView(statePill);

        hardware = label("", 12, MUTED);
        topChrome.addView(hardware, new LinearLayout.LayoutParams(-1, dp(22)));
        LinearLayout menu = row();
        menu.addView(actionButton("System", CHROME, this::powerMenu));
        menu.addView(actionButton("Settings", CHROME, this::fusionSettingsGrid));
        menu.addView(actionButton("View", CHROME, () -> { if (logPanel != null) logPanel.setVisibility(logPanel.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE); }));
        menu.addView(actionButton("Tools", CHROME, this::virtualMachineMenu));
        menu.addView(actionButton("Debug", CHROME, this::terminalDialog));
        menu.addView(actionButton("Help", CHROME, () -> new AlertDialog.Builder(this).setTitle("OS Vision Computer 1.0").setMessage("QEMU ARM64 / MTTCG. Pause and resume via System. Hardware changes require restart. PCSX2-inspired interface.").setPositiveButton("OK", null).show()));
        topChrome.addView(horizontal(menu));
        topChrome.addView(fusionToolbar());

        LinearLayout body = row();
        body.setGravity(Gravity.TOP);
        root.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));

        library = column();
        library.setBackground(back(CHROME, 10));
        library.setPadding(dp(8), dp(8), dp(8), dp(8));
        LinearLayout.LayoutParams sidebar = new LinearLayout.LayoutParams(dp(200), -1);
        sidebar.rightMargin = dp(8);
        body.addView(library, sidebar);
        ScrollView machineList = new ScrollView(this);
        library.addView(machineList, new LinearLayout.LayoutParams(-1, 0, 1));
        machineList.addView(column());
        library.addView(actionButton("+ New VM", PANEL, this::createMachine));

        LinearLayout workstation = column();
        workstation.setBackground(back(CHROME, 10));
        workstation.setPadding(dp(8), dp(8), dp(8), dp(8));
        body.addView(workstation, new LinearLayout.LayoutParams(0, -1, 1));

        stallBanner = buildStallBanner();
        stallBanner.setVisibility(View.GONE);
        workstation.addView(stallBanner);

        workstation.addView(console, new LinearLayout.LayoutParams(-1, 0, 1));

        telemetryBar = label("RAM & disk telemetry ready", 11, MUTED);
        telemetryBar.setPadding(dp(4), dp(4), dp(4), dp(2));
        workstation.addView(telemetryBar);
        workstation.addView(inputBar());

        LinearLayout logHeader = row();
        logHeader.addView(label("Diagnostics & QMP Log", 12, ACCENT), new LinearLayout.LayoutParams(0, -2, 1));
        logHeader.addView(
                actionButton(
                        "Copy",
                        TILE,
                        () -> {
                            ClipboardManager clipboard = getSystemService(ClipboardManager.class);
                            if (clipboard != null) {
                                clipboard.setPrimaryClip(
                                        ClipData.newPlainText(
                                                "OS Vision Computer 1.0 VM log", diagnostics.toString()));
                                Toast.makeText(this, "Log copied", Toast.LENGTH_SHORT).show();
                            }
                        }));
        workstation.addView(logHeader);

        logPanel = new ScrollView(this);
        logPanel.setBackground(back(BG, 8));
        logPanel.setPadding(dp(8), dp(6), dp(8), dp(6));
        logs = label("", 11, MUTED);
        logs.setTypeface(Typeface.MONOSPACE);
        logs.setTextIsSelectable(true);
        logPanel.addView(logs);
        workstation.addView(logPanel, new LinearLayout.LayoutParams(-1, dp(104)));
        logPanel.setVisibility(View.VISIBLE);

        refreshMachine();
        updateLibraryVisibility();
        setContentView(root);
    }

    private View fusionToolbar() {
        LinearLayout actions = row();
        actions.addView(actionButton("System ▾", TILE, this::chooseMachine));
        actions.addView(actionButton("▶ Start", 0xff1d4f6b, this::bootMenu));
        actions.addView(actionButton("Pause", TILE, () -> { if (service != null) service.command("stop"); }));
        actions.addView(actionButton("Resume", TILE, () -> { if (service != null) service.command("cont"); }));
        actions.addView(actionButton("Power", TILE, this::powerMenu));
        actions.addView(actionButton("Virtual Machine ▾", TILE, this::virtualMachineMenu));
        actions.addView(actionButton("Terminal", TILE, this::terminalDialog));
        actions.addView(actionButton("⚙ Settings", TILE, this::fusionSettingsGrid));
        actions.addView(
                actionButton(
                        "Logs",
                        TILE,
                        () ->
                                logPanel.setVisibility(
                                        logPanel.getVisibility() == View.VISIBLE
                                                ? View.GONE
                                                : View.VISIBLE)));
        return horizontal(actions);
    }

    private LinearLayout buildStallBanner() {
        LinearLayout banner = column();
        banner.setBackground(back(WARN_BG, 8));
        banner.setPadding(dp(10), dp(8), dp(10), dp(8));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(6);
        banner.setLayoutParams(lp);

        TextView heading = label("⚠ Guest Idle / Unresponsive (Confirmation Required)", 13, WARN_AMBER);
        heading.setTypeface(Typeface.DEFAULT_BOLD);
        banner.addView(heading);

        stallSummary = label("", 12, TEXT);
        banner.addView(stallSummary);

        LinearLayout buttons = row();
        buttons.addView(
                actionButton(
                        "Keep Waiting",
                        TILE,
                        () -> {
                            if (service != null) service.snoozeStallAlert();
                        }));
        buttons.addView(
                actionButton(
                        "Soft Reset",
                        0xff6b441d,
                        () ->
                                new AlertDialog.Builder(this)
                                        .setTitle("Confirm Soft Reset")
                                        .setMessage(
                                                "Send QMP system_reset to the guest? Your virtual disk and ISO stay intact, though unsaved installer progress will restart.")
                                        .setNegativeButton("Keep Waiting", null)
                                        .setPositiveButton(
                                                "Soft Reset",
                                                (d, i) -> {
                                                    if (service != null)
                                                        service.command("system_reset");
                                                })
                                        .show()));
        buttons.addView(
                actionButton(
                        "Recovery Preset",
                        0xff6b2222,
                        () ->
                                new AlertDialog.Builder(this)
                                        .setTitle("Switch to Experimental A72 Recovery?")
                                        .setMessage(
                                                "Power off the current session and keep your existing virtual disk and ISO intact. You can then start 'Experimental — Cortex A72 / GICv2 / single TCG'.")
                                        .setNegativeButton("Cancel", null)
                                        .setPositiveButton(
                                                "Stop VM",
                                                (d, i) -> {
                                                    if (service != null) service.stopVm();
                                                })
                                        .show()));
        banner.addView(horizontal(buttons));
        return banner;
    }

    private View inputBar() {
        LinearLayout tools = row();
        tools.addView(actionButton("Esc", TILE, () -> console.tapKey(0xff1b)));
        tools.addView(actionButton("Enter", TILE, () -> console.tapKey(0xff0d)));
        tools.addView(actionButton("↑", TILE, () -> console.tapKey(0xff52)));
        tools.addView(actionButton("↓", TILE, () -> console.tapKey(0xff54)));
        tools.addView(
                actionButton(
                        "Ctrl+Alt+Del",
                        TILE,
                        () -> console.combo(new int[] {0xffe3, 0xffe9, 0xffff})));
        tools.addView(actionButton("Shift+F10", TILE, () -> { if (service != null) service.command("hmp:sendkey shift-f10 500"); }));
        tools.addView(actionButton("Type…", TILE, this::typeDialog));
        return horizontal(tools);
    }

    private void virtualMachineMenu() {
        String[] items = {
            "Send Ctrl+Alt+Del",
            "Inspect All vCPU Registers (QMP)",
            "Inspect Disk I/O Stats (QMP)",
            "Query VM Execution Status",
            "Power On to UEFI Firmware (Verify Pair)",
            "Import Install Media (ISO)…",
            "Reset UEFI Variables (Safe Backup)",
            "Guest Memory…"
        };
        new AlertDialog.Builder(this)
                .setTitle("Virtual Machine")
                .setItems(
                        items,
                        (d, i) -> {
                            switch (i) {
                                case 0:
                                    console.combo(new int[] {0xffe3, 0xffe9, 0xffff});
                                    break;
                                case 1:
                                    if (service != null) service.command("cpu-diagnostics");
                                    break;
                                case 2:
                                    if (service != null) service.command("query-blockstats");
                                    break;
                                case 3:
                                    if (service != null) service.command("query-status");
                                    break;
                                case 4:
                                    if (available()) startWithBoot(VmLauncher.Boot.FIRMWARE);
                                    break;
                                case 5:
                                    pickInstaller();
                                    break;
                                case 6:
                                    confirmResetUefi();
                                    break;
                                case 7:
                                    guestMemoryMenu();
                                    break;
                            }
                        })
                .show();
    }

    private void fusionSettingsGrid() {
        LinearLayout sheet = column();
        sheet.setBackgroundColor(CHROME);
        sheet.setPadding(dp(12), dp(12), dp(12), dp(12));

        String hostMem = service != null ? service.hostMemorySnapshot() : "";
        if (!hostMem.isEmpty()) {
            TextView hostInfo = label(hostMem, 11, ACCENT);
            hostInfo.setPadding(dp(4), 0, dp(4), dp(10));
            sheet.addView(hostInfo);
        }

        AlertDialog[] holder = new AlertDialog[1];
        boolean expRam = memory() < FusionPolicy.WINDOWS_RECOMMENDED_MIN_MIB;

        LinearLayout row1 = row();
        row1.addView(
                settingsTile(
                        "⚙ Processors & Memory",
                        cores()
                                + " vCPU · "
                                + memory()
                                + " MiB"
                                + (expRam ? " [Experimental]" : "")
                                + (fileBackedRam() ? " · File-backed"
                                        : adaptiveRam() ? " · Adaptive" : " · Manual"),
                        () -> {
                            holder[0].dismiss();
                            hardwareDialog();
                        }),
                tileParams());
        row1.addView(
                settingsTile(
                        "🖥 Startup & Firmware",
                        firmwareProfile().label,
                        () -> {
                            holder[0].dismiss();
                            firmwareDialog();
                        }),
                tileParams());
        sheet.addView(row1);

        LinearLayout row2 = row();
        boolean hasDisk = service != null && service.hasSystemDisk(selected);
        boolean hasIso = service != null && service.hasInstallerIso(selected);
        row2.addView(
                settingsTile(
                        "💿 Storage & CD/DVD",
                        (hasDisk ? "Disk OK" : "No disk") + " · " + (hasIso ? "ISO attached" : "No ISO"),
                        () -> {
                            holder[0].dismiss();
                            storageDialog();
                        }),
                tileParams());
        row2.addView(
                settingsTile(
                        "🛡 Stall Guard",
                        stallTimeoutSeconds() > 0
                                ? ("Confirm after " + stallTimeoutSeconds() + "s")
                                : "Disabled",
                        () -> {
                            holder[0].dismiss();
                            stallGuardDialog();
                        }),
                tileParams());
        sheet.addView(row2);

        holder[0] =
                new AlertDialog.Builder(this)
                        .setTitle("Settings — " + name(selected))
                        .setView(sheet)
                        .setPositiveButton("Done", null)
                        .show();
    }

    private View settingsTile(String heading, String sub, Runnable click) {
        LinearLayout card = column();
        card.setBackground(back(TILE, 10));
        card.setPadding(dp(12), dp(12), dp(12), dp(12));
        TextView h = label(heading, 13, TEXT);
        h.setTypeface(Typeface.DEFAULT_BOLD);
        card.addView(h);
        TextView s = label(sub, 11, MUTED);
        s.setPadding(0, dp(4), 0, 0);
        card.addView(s);
        card.setOnClickListener(v -> click.run());
        return card;
    }

    private LinearLayout.LayoutParams tileParams() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
        lp.setMargins(dp(4), dp(4), dp(4), dp(4));
        return lp;
    }

    private void bootMenu() {
        if (!available()) return;
        String[] choices = {
            "System disk (Default: max CPU + RAMFB)",
            "ARM64 installer (Default: max CPU + RAMFB)",
            "UEFI firmware",
            "Framebuffer probe",
            "UEFI media probe",
            "Installer — VGA display",
            "Installer — SCSI optical drive",
            "Installer — Neoverse N1 CPU",
            "Recovery — ISO only, single CPU",
            "Experimental — Cortex A72 / GICv2 / single TCG",
            "Experimental — VirtIO GPU"
        };
        new AlertDialog.Builder(this)
                .setTitle("Start Virtual Machine")
                .setItems(choices, (d, i) -> startWithBoot(VmLauncher.Boot.values()[i]))
                .show();
    }

    private void startWithBoot(VmLauncher.Boot boot) {
        if (service == null || !available()) return;
        diagnostics.setLength(0);
        logs.setText("");
        logPanel.setVisibility(View.VISIBLE);
        boolean diagnostic =
                boot == VmLauncher.Boot.PROBE || boot == VmLauncher.Boot.UEFI_MEDIA_PROBE;
        service.startVm(
                selected,
                name(selected),
                boot,
                diagnostic ? 512 : memory(),
                diagnostic ? 1 : cores(),
                !diagnostic && adaptiveRam(),
                fileBackedRam(),
                tunedTcg(),
                virtioDisk(),
                firmwareProfile(),
                stallTimeoutSeconds());
    }

    private void guestMemoryMenu() {
        Integer[] targets = {null, 2048, 1450, 4096};
        new AlertDialog.Builder(this)
                .setTitle("Guest Memory")
                .setItems(new String[] {"Inspect memory", "Request 2048 MiB balloon target",
                        "Request 1450 MiB balloon target (experimental)", "Restore 4096 MiB"}, (dialog, index) -> {
                    if (service == null) return;
                    logPanel.setVisibility(View.VISIBLE);
                    service.guestMemory(targets[index]);
                })
                .show();
    }

    private void powerMenu() {
        String[] names = {"Pause", "Resume", "Restart (Soft Reset)", "Request Shutdown", "Power Off"};
        String[] commands = {"stop", "cont", "system_reset", "system_powerdown"};
        new AlertDialog.Builder(this)
                .setTitle("Virtual Machine Power")
                .setItems(
                        names,
                        (d, i) -> {
                            if (service == null) return;
                            if (i < commands.length) service.command(commands[i]);
                            else
                                new AlertDialog.Builder(this)
                                        .setMessage("Cut power to the virtual machine?")
                                        .setNegativeButton("Cancel", null)
                                        .setPositiveButton(
                                                "Power off", (dialog, id) -> service.stopVm())
                                        .show();
                        })
                .show();
    }

    private void hardwareDialog() {
        if (!available()) return;
        LinearLayout fields = column();
        fields.setPadding(dp(20), dp(8), dp(20), 0);
        if (service != null) {
            fields.addView(label(service.hostMemorySnapshot(), 12, ACCENT));
        }
        fields.addView(
                label(
                        "Windows 11 ARM64 requires 4096 MiB. Values below 4096 MiB are experimental.",
                        11,
                        WARN_AMBER));
        EditText ram = number(fields, "Target Memory (MiB, 512–6144)", memory());
        EditText vcpu = number(fields, "Virtual Processors (1–8)", cores());
        CheckBox adaptive = new CheckBox(this);
        adaptive.setText("Adaptive RAM (block launch if safe headroom is below 512 MiB)");
        adaptive.setChecked(adaptiveRam());
        fields.addView(adaptive);
        CheckBox fileBacked = new CheckBox(this);
        fileBacked.setText("File-backed RAM (experimental, 4096 MiB only)");
        fileBacked.setChecked(fileBackedRam());
        fields.addView(fileBacked);
        CheckBox tuned = new CheckBox(this);
        tuned.setText("384 MiB TCG cache and preferred performance cores (experimental)");
        tuned.setChecked(tunedTcg());
        fields.addView(tuned);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(fields);

        new AlertDialog.Builder(this)
                .setTitle("Processors & Memory")
                .setView(scroll)
                .setNegativeButton("Cancel", null)
                .setPositiveButton(
                        "Save",
                        (d, i) -> {
                            try {
                                int mib = Integer.parseInt(ram.getText().toString().trim());
                                int cpu = Integer.parseInt(vcpu.getText().toString().trim());
                                if (mib < 512 || mib > 6144 || cpu < 1 || cpu > 8)
                                    throw new NumberFormatException();
                                if (fileBacked.isChecked()
                                        && mib != FusionPolicy.WINDOWS_RECOMMENDED_MIN_MIB) {
                                    Toast.makeText(this,
                                                    "Set target memory to 4096 MiB for file-backed RAM.",
                                                    Toast.LENGTH_LONG)
                                            .show();
                                    return;
                                }
                                if (tuned.isChecked() && (!fileBacked.isChecked() || cpu != 4)) {
                                    Toast.makeText(this, "Enable file-backed RAM and set 4 vCPUs for TCG tuning.",
                                            Toast.LENGTH_LONG).show();
                                    return;
                                }
                                settings.edit()
                                        .putInt(selected + ".ram", mib)
                                        .putInt(selected + ".cpu", cpu)
                                        .putBoolean(selected + ".adaptiveRam", adaptive.isChecked())
                                        .putBoolean(selected + ".fileBackedRam", fileBacked.isChecked())
                                        .putBoolean(selected + ".tunedTcg", tuned.isChecked())
                                        .apply();
                                refreshMachine();
                            } catch (NumberFormatException error) {
                                Toast.makeText(
                                                this,
                                                "Enter 512–6144 MiB and 1–8 vCPUs.",
                                                Toast.LENGTH_LONG)
                                        .show();
                            }
                        })
                .show();
    }

    private void firmwareDialog() {
        if (!available()) return;
        boolean altBundled = service != null && service.hasAlternativeFirmwareAsset(selected);
        boolean customReady = service != null && service.hasCustomFirmwarePair(selected);
        String[] choices = {
            "Primary EDK2 (bundled, preserves vars-600.fd)",
            "Alternative EDK2 (" + (altBundled ? "bundled pair" : "requires code-alt + vars-alt") + ")",
            "Custom UEFI Pair (" + (customReady ? "validated & ready" : "import CODE + VARS") + ")",
            "Import matched 64 MiB UEFI CODE + VARS pair…",
            "Reset UEFI variables for active profile (backs up safely)"
        };
        new AlertDialog.Builder(this)
                .setTitle("Startup & Firmware")
                .setItems(
                        choices,
                        (d, i) -> {
                            if (i == 0) setFirmwareProfile(VmLauncher.FirmwareProfile.PRIMARY);
                            else if (i == 1)
                                setFirmwareProfile(VmLauncher.FirmwareProfile.ALTERNATIVE);
                            else if (i == 2) setFirmwareProfile(VmLauncher.FirmwareProfile.CUSTOM);
                            else if (i == 3) startCustomFirmwarePairImport();
                            else if (i == 4) confirmResetUefi();
                        })
                .show();
    }

    private void startCustomFirmwarePairImport() {
        if (!available()) return;
        pendingCustomCodeUri = null;
        new AlertDialog.Builder(this)
                .setTitle("Import Matched UEFI CODE + VARS Pair")
                .setMessage(
                        "Select two matching 64 MiB raw EDK2/AAVMF files:\n1. First pick the UEFI CODE image (unit 0).\n2. Next pick the matching UEFI VARS template (unit 1).\n\nBoth files are checked for 64 MiB pflash size and EDK2 Firmware Volume compatibility before saving.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton(
                        "Step 1: Select CODE…",
                        (d, i) -> {
                            Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*");
                            pick.addCategory(Intent.CATEGORY_OPENABLE);
                            startActivityForResult(pick, PICK_FIRMWARE_CODE);
                        })
                .show();
    }

    private void storageDialog() {
        boolean hasDisk = service != null && service.hasSystemDisk(selected);
        boolean hasIso = service != null && service.hasInstallerIso(selected);
        String summary =
                "Virtual Disk (system.qcow2): "
                        + (hasDisk ? "Present (preserved)" : "Created on first installer boot")
                        + "\nInstall Media (installer.iso): "
                        + (hasIso ? "Attached on installer boot" : "None imported");
        CheckBox useVirtio = new CheckBox(this);
        useVirtio.setText("Use VirtIO system disk with I/O thread (ARM64 viostor driver required)");
        useVirtio.setChecked(virtioDisk());
        if (service == null || !service.busy()) {
            useVirtio.setOnCheckedChangeListener((button, checked) ->
                    settings.edit().putBoolean(selected + ".virtioDisk", checked).apply());
        } else {
            useVirtio.setEnabled(false);
        }
        new AlertDialog.Builder(this)
                .setTitle("Storage & CD/DVD")
                .setMessage(summary)
                .setView(useVirtio)
                .setNegativeButton("Close", null)
                .setPositiveButton("Import ISO…", (d, i) -> pickInstaller())
                .setNeutralButton("Driver ISO…", (d, i) -> pickIso(PICK_DRIVER_ISO))
                .show();
    }

    private void stallGuardDialog() {
        String[] labels = {
            "Confirm after 90 seconds (all vCPUs + Disk I/O flat)",
            "Confirm after 120 seconds (Recommended)",
            "Confirm after 240 seconds (Slow Windows setup)",
            "Disable stall alerts"
        };
        int[] values = {90, 120, 240, 0};
        new AlertDialog.Builder(this)
                .setTitle("Stall Guard (Never Auto-Resets)")
                .setItems(
                        labels,
                        (d, i) -> {
                            settings.edit().putInt(selected + ".stallSec", values[i]).apply();
                            refreshMachine();
                        })
                .show();
    }

    private void confirmResetUefi() {
        if (!available() || service == null) return;
        VmLauncher.FirmwareProfile active = firmwareProfile();
        new AlertDialog.Builder(this)
                .setTitle("Reset UEFI Settings (" + active.label + ")")
                .setMessage(
                        "Back up this profile's firmware variables and start with clean UEFI settings. Your virtual disk and ISO remain untouched.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Reset", (d, i) -> service.resetFirmware(selected, active))
                .show();
    }

    private void pickInstaller() {
        pickIso(PICK_ISO);
    }

    private void pickIso(int request) {
        if (!available()) return;
        Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*");
        pick.addCategory(Intent.CATEGORY_OPENABLE);
        startActivityForResult(pick, request);
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (result != RESULT_OK || data == null || data.getData() == null || service == null) {
            if (request == PICK_FIRMWARE_VARS) pendingCustomCodeUri = null;
            return;
        }
        if (request == PICK_ISO || request == PICK_DRIVER_ISO) {
            service.importIso(selected, name(selected), data.getData(), request == PICK_DRIVER_ISO);
        } else if (request == PICK_FIRMWARE_CODE) {
            pendingCustomCodeUri = data.getData();
            Toast.makeText(this, "Step 2: Select matching 64 MiB VARS file", Toast.LENGTH_LONG)
                    .show();
            Intent pickVars = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*");
            pickVars.addCategory(Intent.CATEGORY_OPENABLE);
            startActivityForResult(pickVars, PICK_FIRMWARE_VARS);
        } else if (request == PICK_FIRMWARE_VARS) {
            Uri codeUri = pendingCustomCodeUri;
            pendingCustomCodeUri = null;
            if (codeUri != null) {
                setFirmwareProfile(VmLauncher.FirmwareProfile.CUSTOM);
                service.importCustomFirmwarePair(selected, name(selected), codeUri, data.getData());
            }
        }
    }

    private void terminalDialog() {
        LinearLayout panel = column();
        panel.setPadding(dp(12), dp(8), dp(12), dp(8));
        LinearLayout tabs = row();
        panel.addView(horizontal(tabs));
        TextView info = label("", 12, TEXT);
        panel.addView(info);
        EditText input = new EditText(this);
        input.setSingleLine(true);
        panel.addView(input);
        TextView output = label("", 12, TEXT);
        output.setTypeface(Typeface.MONOSPACE);
        output.setTextIsSelectable(true);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(output);
        panel.addView(scroll, new LinearLayout.LayoutParams(-1, dp(220)));
        LinearLayout keys = row();
        panel.addView(horizontal(keys));
        final int[] mode = {0};
        final Process[] shell = {null};
        final boolean[] closed = {false};
        Runnable refresh = () -> {
            info.setText(mode[0] == 0 ? "Windows guest: open CMD first; output appears on the VM display."
                    : mode[0] == 1 ? "Android host shell: app sandbox, no root. Commands affect host files."
                    : "QEMU monitor: HMP commands (sendkey shift-f10, info status); results in Diagnostics & QMP Log.");
            input.setHint(mode[0] == 0 ? "Windows command" : mode[0] == 1 ? "Android shell command" : "sendkey shift-f10");
            output.setText("");
        };
        String[] names = {"Guest", "Host shell", "QMP"};
        for (int i = 0; i < names.length; i++) {
            final int index = i;
            tabs.addView(actionButton(names[i], TILE, () -> { mode[0] = index; refresh.run(); }));
        }
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Terminal")
                .setView(panel).setNegativeButton("Close", null).create();
        keys.addView(actionButton("Open Windows CMD", TILE, () -> {
            dialog.dismiss();
            if (service != null) service.command("hmp:sendkey shift-f10 500");
        }));
        keys.addView(actionButton("Run", TILE, () -> {
            String command = input.getText().toString();
            if (command.trim().isEmpty()) return;
            if (mode[0] == 0) {
                dialog.dismiss();
                console.requestFocus();
                command.codePoints().forEach(cp -> console.tapKey(cp <= 255 ? cp : 0x01000000 | cp));
                console.tapKey(0xff0d);
            } else if (mode[0] == 2) {
                if (service == null) { output.setText("VM service unavailable"); return; }
                service.command("hmp:" + command.trim());
                output.setText("Requested. See Diagnostics & QMP Log.");
            } else {
                if (shell[0] != null) { output.setText("A host command is already running."); return; }
                output.setText("$ " + command + "\n");
                try {
                    Process p = new ProcessBuilder("/system/bin/sh", "-c", command)
                            .directory(getFilesDir()).redirectErrorStream(true).start();
                    shell[0] = p;
                    p.getOutputStream().close();
                    new Thread(() -> {
                        StringBuilder tail = new StringBuilder();
                        try (java.io.InputStreamReader reader = new java.io.InputStreamReader(p.getInputStream(), java.nio.charset.StandardCharsets.UTF_8)) {
                            char[] buffer = new char[2048];
                            int n;
                            while ((n = reader.read(buffer)) != -1) {
                                tail.append(buffer, 0, n);
                                if (tail.length() > 16000) tail.delete(0, tail.length() - 16000);
                            }
                            tail.append("\nExit: ").append(p.waitFor());
                        } catch (Exception e) { tail.append("\n").append(e.getMessage()); }
                        String result = tail.toString();
                        runOnUiThread(() -> {
                            if (shell[0] == p) shell[0] = null;
                            if (!closed[0] && mode[0] == 1) output.setText(result);
                        });
                    }, "fusion-host-shell").start();
                } catch (Exception e) { output.setText(e.toString()); }
            }
        }));
        keys.addView(actionButton("Stop host command", TILE, () -> {
            if (shell[0] != null) shell[0].destroy();
        }));
        dialog.setOnDismissListener(d -> {
            closed[0] = true;
            if (shell[0] != null) shell[0].destroy();
        });
        refresh.run();
        dialog.show();
    }

    private void typeDialog() {
        EditText input = new EditText(this);
        input.setSingleLine();
        new AlertDialog.Builder(this)
                .setTitle("Type into the guest")
                .setView(input)
                .setNegativeButton("Cancel", null)
                .setPositiveButton(
                        "Send",
                        (d, i) ->
                                input.getText()
                                        .toString()
                                        .codePoints()
                                        .forEach(
                                                cp ->
                                                        console.tapKey(
                                                                cp <= 255 ? cp : 0x01000000 | cp)))
                .show();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (console != null
                && (console.hasFocus() || (event.getDevice() != null && !event.getDevice().isVirtual() && (event.getSource() & android.view.InputDevice.SOURCE_KEYBOARD) == android.view.InputDevice.SOURCE_KEYBOARD && !(getCurrentFocus() instanceof EditText)))
                && event.getKeyCode() != KeyEvent.KEYCODE_BACK
                && console.forwardKey(event)) return true;
        return super.dispatchKeyEvent(event);
    }

    private void chooseMachine() {
        if (!available()) return;
        ArrayList<String> machines = machines();
        String[] names = machines.stream().map(this::name).toArray(String[]::new);
        new AlertDialog.Builder(this)
                .setTitle("Virtual Machine Library")
                .setItems(names, (d, i) -> select(machines.get(i)))
                .setPositiveButton("+ New VM", (d, i) -> createMachine())
                .show();
    }

    private void createMachine() {
        if (!available()) return;
        EditText entry = new EditText(this);
        entry.setSingleLine();
        entry.setHint("Virtual machine name");
        new AlertDialog.Builder(this)
                .setTitle("Create ARM64 Virtual Machine")
                .setView(entry)
                .setNegativeButton("Cancel", null)
                .setPositiveButton(
                        "Create",
                        (d, i) -> {
                            String id = UUID.randomUUID().toString();
                            HashSet<String> ids = new HashSet<>(machines());
                            ids.add(id);
                            String name = entry.getText().toString().trim();
                            settings.edit()
                                    .putStringSet("ids", ids)
                                    .putString(id + ".name", name.isEmpty() ? "ARM64 VM" : name)
                                    .apply();
                            select(id);
                        })
                .show();
    }

    private ArrayList<String> machines() {
        ArrayList<String> ids =
                new ArrayList<>(settings.getStringSet("ids", Collections.singleton("default")));
        ids.sort((left, right) -> name(left).compareToIgnoreCase(name(right)));
        return ids;
    }

    private void select(String id) {
        if (!available()) return;
        selected = id;
        settings.edit().putString("active", id).apply();
        refreshMachine();
    }

    private void refreshMachine() {
        title.setText(name(selected));
        boolean expRam = memory() < FusionPolicy.WINDOWS_RECOMMENDED_MIN_MIB;
        hardware.setText(
                cores()
                        + " vCPU · "
                        + memory()
                        + " MiB"
                        + (expRam ? " [Experimental RAM]" : "")
                        + (fileBackedRam() ? " · File-backed" : adaptiveRam() ? " · Adaptive" : "")
                        + " · "
                        + firmwareProfile().label);
        LinearLayout rows = (LinearLayout) ((ScrollView) library.getChildAt(0)).getChildAt(0);
        rows.removeAllViews();
        TextView hdr = label("VIRTUAL MACHINES", 11, MUTED);
        hdr.setPadding(dp(4), dp(2), dp(4), dp(6));
        rows.addView(hdr);
        for (String id : machines()) {
            Button item = actionButton(name(id), id.equals(selected) ? 0xff1d4f6b : PANEL, () -> select(id));
            item.setTextColor(id.equals(selected) ? TEXT : MUTED);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(42));
            lp.setMargins(0, dp(2), 0, dp(2));
            item.setLayoutParams(lp);
            rows.addView(item);
        }
    }

    private String name(String id) {
        return settings.getString(id + ".name", "ARM64 Workstation");
    }

    private int memory() {
        return settings.getInt(selected + ".ram", 4096);
    }

    private int cores() {
        return settings.getInt(selected + ".cpu", 2);
    }

    private boolean adaptiveRam() {
        return settings.getBoolean(selected + ".adaptiveRam", true);
    }

    private boolean fileBackedRam() {
        return settings.getBoolean(selected + ".fileBackedRam", false);
    }

    private boolean tunedTcg() {
        return settings.getBoolean(selected + ".tunedTcg", false);
    }

    private boolean virtioDisk() {
        return settings.getBoolean(selected + ".virtioDisk", false);
    }

    private int stallTimeoutSeconds() {
        return settings.getInt(selected + ".stallSec", 120);
    }

    private VmLauncher.FirmwareProfile firmwareProfile() {
        String raw = settings.getString(selected + ".fw", VmLauncher.FirmwareProfile.PRIMARY.name());
        try {
            return VmLauncher.FirmwareProfile.valueOf(raw);
        } catch (IllegalArgumentException ignored) {
            return VmLauncher.FirmwareProfile.PRIMARY;
        }
    }

    private void setFirmwareProfile(VmLauncher.FirmwareProfile profile) {
        settings.edit().putString(selected + ".fw", profile.name()).apply();
        refreshMachine();
    }

    private boolean available() {
        if (service == null || !service.busy()) return true;
        Toast.makeText(this, "Power off the current VM first.", Toast.LENGTH_SHORT).show();
        return false;
    }

    @Override
    public void onStateSnapshot(
            String status,
            String telemetry,
            String existingLogs,
            File socket,
            Process process,
            VmLauncher.StallReport stall) {
        if (disposed) return;
        onStatus(status);
        if (telemetry != null && !telemetry.isEmpty()) telemetryBar.setText(telemetry);
        diagnostics.setLength(0);
        if (existingLogs != null) diagnostics.append(existingLogs);
        logs.setText(diagnostics);
        logPanel.post(() -> logPanel.fullScroll(View.FOCUS_DOWN));
        if (socket != null && process != null && process.isAlive()) {
            console.connect(socket, process);
        }
        if (stall != null) onStallDetected(stall);
        else onStallCleared();
    }

    @Override
    public void onStatus(String text) {
        if (disposed) return;
        statePill.setText(text);
        statePill.setTextColor("Powered off".equals(text) ? MUTED : OK_GREEN);
        if ("Powered off".equals(text)) console.disconnect();
    }

    @Override
    public void onLog(String text) {
        appendLogLine(text);
    }

    private void appendLogLine(String text) {
        runOnUiThread(
                () -> {
                    if (disposed) return;
                    diagnostics.append(text).append('\n');
                    if (diagnostics.length() > 64000)
                        diagnostics.delete(0, diagnostics.length() - 64000);
                    logs.setText(diagnostics);
                    logPanel.post(() -> logPanel.fullScroll(View.FOCUS_DOWN));
                    if (text.startsWith("VM failed")
                            || text.startsWith("Import failed")
                            || text.startsWith("Firmware import rejected")
                            || text.startsWith("QEMU exited")) {
                        logPanel.setVisibility(View.VISIBLE);
                    }
                });
    }

    @Override
    public void onConsole(File socket, Process process) {
        if (!disposed) console.connect(socket, process);
    }

    @Override
    public void onTelemetry(String summary) {
        if (!disposed) telemetryBar.setText(summary);
    }

    @Override
    public void onStallDetected(VmLauncher.StallReport report) {
        if (disposed) return;
        stallSummary.setText(
                "No vCPU register or disk I/O progress across "
                        + report.cpuCount
                        + " vCPU(s) for "
                        + report.idleSeconds
                        + "s ("
                        + report.programCounters
                        + ", total disk="
                        + (report.totalDiskBytes >> 20)
                        + " MiB / "
                        + report.totalDiskOps
                        + " ops). Guest may still be waiting on interrupts.");
        stallBanner.setVisibility(View.VISIBLE);
    }

    @Override
    public void onStallCleared() {
        if (!disposed) stallBanner.setVisibility(View.GONE);
    }

    @Override
    public void onConfigurationChanged(Configuration config) {
        super.onConfigurationChanged(config);
        updateLibraryVisibility();
    }

    private void updateLibraryVisibility() {
        library.setVisibility(
                getResources().getConfiguration().screenWidthDp >= 660 ? View.VISIBLE : View.GONE);
    }

    @Override
    protected void onDestroy() {
        disposed = true;
        if (console != null) console.dispose();
        super.onDestroy();
    }

    private HorizontalScrollView horizontal(View content) {
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.addView(content);
        return scroll;
    }

    private EditText number(LinearLayout group, String caption, int value) {
        group.addView(label(caption, 13, TEXT));
        EditText field = new EditText(this);
        field.setInputType(InputType.TYPE_CLASS_NUMBER);
        field.setText(Integer.toString(value));
        group.addView(field);
        return field;
    }

    private LinearLayout column() {
        LinearLayout result = new LinearLayout(this);
        result.setOrientation(LinearLayout.VERTICAL);
        return result;
    }

    private LinearLayout row() {
        LinearLayout result = new LinearLayout(this);
        result.setGravity(Gravity.CENTER_VERTICAL);
        return result;
    }

    private TextView label(String text, int size, int color) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setGravity(Gravity.CENTER_VERTICAL);
        return view;
    }

    private Button actionButton(String text, int fillColor, Runnable click) {
        Button button = new Button(this);
        button.setText(text);
        button.setAllCaps(false);
        button.setTextSize(12);
        button.setTextColor(TEXT);
        GradientDrawable fill = back(fillColor, 8);
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x364cc9f0), fill, null));
        button.setMinHeight(dp(38));
        button.setPadding(dp(11), 0, dp(11), 0);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, dp(38));
        params.setMargins(dp(3), dp(3), dp(3), dp(3));
        button.setLayoutParams(params);
        button.setOnClickListener(view -> click.run());
        return button;
    }

    private GradientDrawable back(int color, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(radius));
        return drawable;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
