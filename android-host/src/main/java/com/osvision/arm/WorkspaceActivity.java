package com.osvision.arm;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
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

import com.vectras.fusion.VmLauncher;
import com.vectras.fusion.Windows11ArmPreset;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.UUID;

public final class WorkspaceActivity extends Activity implements VmLauncher.Listener {
    private static final int BG = 0xff0e1824;
    private static final int PANEL = 0xff182737;
    private static final int ACCENT = 0xff69deb9;
    private static final int TEXT = 0xffeff6fc;
    private static final int MUTED = 0xffa7bed1;
    private static final int PICK_ISO = 11;
    private static final int PICK_DRIVERS_ISO = 12;
    private final TerminalLog diagnostics = new TerminalLog();
    private SharedPreferences settings;
    private VmLauncher launcher;
    private VncView console;
    private LinearLayout library;
    private TextView title;
    private TextView state;
    private Button powerOff;
    private TextView hardware;
    private AlertDialog terminal;
    private TextView logView;
    private String selected;
    private boolean disposed;

    @Override
    public void onCreate(Bundle saved) {
        super.onCreate(saved);
        settings = getSharedPreferences("machines", MODE_PRIVATE);
        selected = settings.getString("active", "default");
        launcher = new VmLauncher(this, this);
        console =
                new VncView(
                        this,
                        message ->
                                trace(
                                        message.startsWith("Display:")
                                                        || message.startsWith("Input:")
                                                ? "ERROR"
                                                : "INFO",
                                        "console",
                                        message));
        trace(
                "INFO",
                "app",
                "OS Vision Fusion "
                        + BuildConfig.VERSION_NAME
                        + " / Android API "
                        + android.os.Build.VERSION.SDK_INT);
        buildWorkspace();
    }

    private void buildWorkspace() {
        LinearLayout root = column();
        root.setBackgroundColor(BG);
        root.setPadding(dp(12), dp(6), dp(12), dp(8));
        root.setOnApplyWindowInsetsListener(
                (view, insets) -> {
                    if (android.os.Build.VERSION.SDK_INT >= 30) {
                        android.graphics.Insets safe =
                                insets.getInsets(
                                        WindowInsets.Type.systemBars()
                                                | WindowInsets.Type.displayCutout());
                        view.setPadding(
                                safe.left + dp(12),
                                safe.top + dp(6),
                                safe.right + dp(12),
                                safe.bottom + dp(8));
                        return WindowInsets.CONSUMED;
                    }
                    return insets;
                });
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);

        LinearLayout brand = row();
        root.addView(brand);
        TextView name = label("OS Vision Fusion", 22, TEXT);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        brand.addView(name, new LinearLayout.LayoutParams(0, dp(48), 1));
        powerOff = button("Power off", this::confirmPowerOff);
        powerOff.setEnabled(false);
        brand.addView(powerOff);
        root.addView(toolbar());

        LinearLayout body = row();
        body.setGravity(Gravity.TOP);
        root.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));
        library = column();
        library.setBackground(back(PANEL, 12));
        library.setPadding(dp(8), dp(8), dp(8), dp(8));
        LinearLayout.LayoutParams sidebar = new LinearLayout.LayoutParams(dp(190), -1);
        sidebar.rightMargin = dp(10);
        body.addView(library, sidebar);
        ScrollView machineList = new ScrollView(this);
        library.addView(machineList, new LinearLayout.LayoutParams(-1, 0, 1));
        machineList.addView(column());
        library.addView(button("Create VM", this::createMachine));

        LinearLayout workstation = column();
        workstation.setBackground(back(PANEL, 12));
        workstation.setPadding(dp(10), dp(6), dp(10), dp(8));
        body.addView(workstation, new LinearLayout.LayoutParams(0, -1, 1));
        LinearLayout header = row();
        workstation.addView(header);
        title = label("", 19, TEXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        header.addView(title, new LinearLayout.LayoutParams(0, dp(40), 1));
        state = label("Powered off", 13, ACCENT);
        header.addView(state);
        hardware = label("", 13, MUTED);
        workstation.addView(hardware, new LinearLayout.LayoutParams(-1, dp(30)));
        workstation.addView(console, new LinearLayout.LayoutParams(-1, 0, 1));
        workstation.addView(inputBar());

        refreshMachine();
        updateLibraryVisibility();
        setContentView(root);
    }

    private View toolbar() {
        LinearLayout actions = row();
        actions.addView(button("Terminal", this::showTerminal));
        actions.addView(button("Library", this::chooseMachine));
        actions.addView(button("Start", this::bootMenu));
        actions.addView(button("Power", this::powerMenu));
        actions.addView(button("Hardware", this::hardwareDialog));
        actions.addView(button("Install media", () -> pickIso(PICK_ISO)));
        actions.addView(button("VirtIO drivers", () -> pickIso(PICK_DRIVERS_ISO)));
        actions.addView(button("Windows settings", this::windowsSettings));
        return horizontal(actions);
    }

    private View inputBar() {
        LinearLayout tools = row();
        tools.addView(button("Esc", () -> console.tapKey(0xff1b)));
        tools.addView(button("Tab", () -> console.tapKey(0xff09)));
        tools.addView(button("←", () -> console.tapKey(0xff51)));
        tools.addView(button("→", () -> console.tapKey(0xff53)));
        tools.addView(button("↑", () -> console.tapKey(0xff52)));
        tools.addView(button("↓", () -> console.tapKey(0xff54)));
        tools.addView(
                button("Ctrl Alt Del", () -> console.combo(new int[] {0xffe3, 0xffe9, 0xffff})));
        tools.addView(button("Type", this::typeDialog));
        Button mouse = new Button(this);
        mouse.setText("Right click");
        mouse.setAllCaps(false);
        mouse.setOnClickListener(
                view -> {
                    boolean rightClick = !mouse.isSelected();
                    mouse.setSelected(rightClick);
                    console.setButton(rightClick ? 4 : 1);
                    mouse.setText(rightClick ? "Use left click" : "Right click");
                });
        tools.addView(mouse);
        LinearLayout bar = row();
        bar.addView(button("Enter", launcher::pressEnter));
        bar.addView(horizontal(tools), new LinearLayout.LayoutParams(0, -2, 1));
        return bar;
    }

    private HorizontalScrollView horizontal(View content) {
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.addView(content);
        return scroll;
    }

    private void bootMenu() {
        if (!available()) return;
        String[] choices = {
            "System disk",
            "ARM64 installer",
            "UEFI firmware",
            "Framebuffer probe",
            "UEFI media probe",
            "ARM64 installer (compatibility)",
            "Windows 11 ARM64 installer (Vectras)",
            "Windows 11 ARM64 system disk (Vectras)",
            "Vectras USB boot test",
            "Restore Windows snapshot",
            "Windows system disk (RAM framebuffer)"
        };
        new AlertDialog.Builder(this)
                .setTitle("Start virtual machine")
                .setItems(
                        choices,
                        (d, i) -> {
                            VmLauncher.Boot boot = VmLauncher.Boot.values()[i];
                            boolean diagnostic =
                                    boot == VmLauncher.Boot.PROBE
                                            || boot == VmLauncher.Boot.UEFI_MEDIA_PROBE
                                            || boot == VmLauncher.Boot.VECTRAS_MEDIA_PROBE;
                            if (boot == VmLauncher.Boot.WINDOWS_RESTORE) {
                                new AlertDialog.Builder(this)
                                        .setTitle("Restore Windows snapshot?")
                                        .setMessage(
                                                "A compatible snapshot restores both the saved VM"
                                                    + " state and saved disk contents. Changes"
                                                    + " since the snapshot will be discarded.")
                                        .setNegativeButton("Cancel", null)
                                        .setPositiveButton(
                                                "Restore", (dialog, which) -> startWindows(boot))
                                        .show();
                                return;
                            }
                            if (boot.windows()) {
                                startWindows(boot);
                                return;
                            }
                            launcher.start(
                                    selected,
                                    boot,
                                    diagnostic ? 512 : memory(),
                                    diagnostic ? 1 : cores());
                        })
                .show();
    }

    private void startWindows(VmLauncher.Boot boot) {
        launcher.start(
                selected,
                boot,
                settings.getInt(selected + ".windowsRam", Windows11ArmPreset.DEFAULT_MEMORY),
                settings.getInt(selected + ".windowsCpu", Windows11ArmPreset.DEFAULT_CORES),
                settings.getBoolean(selected + ".windowsMaxCpu", false));
    }

    private void powerMenu() {
        if (!launcher.vmActive()) {
            Toast.makeText(this, "Start a virtual machine first.", Toast.LENGTH_SHORT).show();
            return;
        }
        String[] names = {"Pause", "Resume", "Restart", "Shut down guest", "Power off"};
        String[] commands = {"stop", "cont", "system_reset", "system_powerdown"};
        new AlertDialog.Builder(this)
                .setTitle("Virtual machine power")
                .setItems(
                        names,
                        (dialog, index) -> {
                            if (index < commands.length) launcher.command(commands[index]);
                            else confirmPowerOff();
                        })
                .show();
    }

    private void confirmPowerOff() {
        if (!launcher.vmActive() || launcher.poweringOff()) return;
        new AlertDialog.Builder(this)
                .setTitle("Power off virtual machine?")
                .setMessage("Unsaved work inside the guest may be lost.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Power off", (dialog, which) -> launcher.stop())
                .show();
    }

    private void showTerminal() {
        if (terminal != null) return;
        LinearLayout panel = column();
        panel.setBackgroundColor(0xff0c141a);
        LinearLayout actions = row();
        actions.addView(
                button(
                        "Copy log",
                        () -> {
                            getSystemService(ClipboardManager.class)
                                    .setPrimaryClip(
                                            ClipData.newPlainText(
                                                    "Fusion terminal log", diagnostics.copy()));
                            Toast.makeText(this, "Log copied", Toast.LENGTH_SHORT).show();
                        }));
        actions.addView(button("VM status", () -> launcher.command("query-status")));
        actions.addView(button("Storage", () -> launcher.command("query-block")));
        actions.addView(button("Save Windows snapshot", launcher::saveWindowsSnapshot));
        panel.addView(horizontal(actions));

        ScrollView scroll = new ScrollView(this);
        TextView output = label("", 12, 0xffc8ebd6);
        output.setGravity(Gravity.START | Gravity.TOP);
        output.setTypeface(Typeface.MONOSPACE);
        output.setTextIsSelectable(true);
        output.setPadding(dp(12), dp(8), dp(12), dp(8));
        scroll.addView(output);
        int height = getResources().getDisplayMetrics().heightPixels;
        panel.addView(scroll, new LinearLayout.LayoutParams(-1, height / 2));

        AlertDialog dialog =
                new AlertDialog.Builder(this)
                        .setTitle("Terminal log")
                        .setView(panel)
                        .setNegativeButton("Close", null)
                        .create();
        terminal = dialog;
        logView = output;
        dialog.setOnDismissListener(
                ignored -> {
                    terminal = null;
                    logView = null;
                });
        dialog.show();
        output.post(
                new Runnable() {
                    private long displayed = -1;

                    @Override
                    public void run() {
                        if (logView != output) return;
                        long revision = diagnostics.revision();
                        if (revision != displayed && !output.hasSelection()) {
                            boolean following = displayed < 0 || !scroll.canScrollVertically(1);
                            output.setText(diagnostics.copy());
                            displayed = revision;
                            if (following) scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
                        }
                        output.postDelayed(this, 250);
                    }
                });
    }

    private void hardwareDialog() {
        if (!available()) return;
        LinearLayout fields = column();
        fields.setPadding(dp(20), 0, dp(20), 0);
        EditText ram = number(fields, "Memory in MiB", memory());
        EditText vcpu = number(fields, "Virtual processors", cores());
        new AlertDialog.Builder(this)
                .setTitle("Virtual hardware")
                .setView(fields)
                .setNegativeButton("Cancel", null)
                .setPositiveButton(
                        "Save",
                        (d, i) -> {
                            try {
                                int mib = Integer.parseInt(ram.getText().toString());
                                int cpu = Integer.parseInt(vcpu.getText().toString());
                                if (mib < 512 || mib > 6144 || cpu < 1 || cpu > 8)
                                    throw new NumberFormatException();
                                settings.edit()
                                        .putInt(selected + ".ram", mib)
                                        .putInt(selected + ".cpu", cpu)
                                        .apply();
                                trace(
                                        "INFO",
                                        "profile",
                                        "Hardware saved: " + mib + " MiB, " + cpu + " vCPU");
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

    private EditText number(LinearLayout group, String caption, int value) {
        group.addView(label(caption, 14, TEXT));
        EditText field = new EditText(this);
        field.setInputType(InputType.TYPE_CLASS_NUMBER);
        field.setText(Integer.toString(value));
        group.addView(field);
        return field;
    }

    private void windowsSettings() {
        if (!available()) return;
        LinearLayout panel = column();
        panel.setPadding(dp(20), 0, dp(20), 0);
        EditText ram =
                number(
                        panel,
                        "Memory in MiB",
                        settings.getInt(
                                selected + ".windowsRam", Windows11ArmPreset.DEFAULT_MEMORY));
        EditText cpu =
                number(
                        panel,
                        "Virtual processors",
                        settings.getInt(
                                selected + ".windowsCpu", Windows11ArmPreset.DEFAULT_CORES));
        CheckBox maxCpu = new CheckBox(this);
        maxCpu.setText("Use max ARM CPU");
        maxCpu.setChecked(settings.getBoolean(selected + ".windowsMaxCpu", false));
        panel.addView(maxCpu);
        new AlertDialog.Builder(this)
                .setTitle("Windows 11 ARM64 settings")
                .setView(panel)
                .setNegativeButton("Cancel", null)
                .setPositiveButton(
                        "Save",
                        (dialog, index) -> {
                            try {
                                int memory = Integer.parseInt(ram.getText().toString());
                                int cores = Integer.parseInt(cpu.getText().toString());
                                if (memory < 4096 || memory > 6144 || cores < 2 || cores > 8) {
                                    throw new NumberFormatException();
                                }
                                settings.edit()
                                        .putInt(selected + ".windowsRam", memory)
                                        .putInt(selected + ".windowsCpu", cores)
                                        .putBoolean(selected + ".windowsMaxCpu", maxCpu.isChecked())
                                        .apply();
                            } catch (NumberFormatException error) {
                                Toast.makeText(
                                                this,
                                                "Use 4096–6144 MiB and 2–8 virtual processors.",
                                                Toast.LENGTH_LONG)
                                        .show();
                            }
                        })
                .show();
    }

    private void pickIso(int request) {
        if (!available()) return;
        Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*");
        pick.addCategory(Intent.CATEGORY_OPENABLE);
        trace(
                "INFO",
                "media",
                request == PICK_DRIVERS_ISO
                        ? "Opening driver ISO picker"
                        : "Opening installer picker");
        startActivityForResult(pick, request);
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != PICK_ISO && request != PICK_DRIVERS_ISO) return;
        if (result == RESULT_OK && data != null && data.getData() != null) {
            launcher.importIso(selected, data.getData(), request == PICK_DRIVERS_ISO);
        } else {
            trace("INFO", "media", "Installer selection cancelled");
        }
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
                                        .forEach(cp -> console.typeCharacter(cp)))
                .show();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (console.hasFocus()
                && event.getKeyCode() != KeyEvent.KEYCODE_BACK
                && console.forwardKey(event)) return true;
        return super.dispatchKeyEvent(event);
    }

    private void chooseMachine() {
        if (!available()) return;
        ArrayList<String> machines = machines();
        String[] names = machines.stream().map(this::name).toArray(String[]::new);
        new AlertDialog.Builder(this)
                .setTitle("Virtual machine library")
                .setItems(names, (d, i) -> select(machines.get(i)))
                .setPositiveButton("Create VM", (d, i) -> createMachine())
                .show();
    }

    private void createMachine() {
        if (!available()) return;
        EditText entry = new EditText(this);
        entry.setSingleLine();
        entry.setHint("Virtual machine name");
        new AlertDialog.Builder(this)
                .setTitle("Create ARM64 virtual machine")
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
                            trace("INFO", "profile", "Virtual machine created");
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
        trace("INFO", "profile", "Virtual machine selected");
        settings.edit().putString("active", id).apply();
        refreshMachine();
    }

    private void refreshMachine() {
        title.setText(name(selected));
        hardware.setText(cores() + " vCPU   ·   " + memory() + " MiB   ·   64 GiB thin disk");
        LinearLayout rows = (LinearLayout) ((ScrollView) library.getChildAt(0)).getChildAt(0);
        rows.removeAllViews();
        rows.addView(label("Virtual machines", 13, MUTED));
        for (String id : machines()) {
            Button item = button(name(id), () -> select(id));
            item.setTextColor(id.equals(selected) ? ACCENT : TEXT);
            rows.addView(item);
        }
    }

    private String name(String id) {
        return settings.getString(id + ".name", "ARM64 Workstation");
    }

    private int memory() {
        return settings.getInt(selected + ".ram", 2048);
    }

    private int cores() {
        return settings.getInt(selected + ".cpu", 2);
    }

    private boolean available() {
        if (!launcher.busy()) return true;
        trace("WARN", "app", "Action unavailable while the VM or media import is active");
        Toast.makeText(this, "Power off the current VM first.", Toast.LENGTH_SHORT).show();
        return false;
    }

    @Override
    public void status(String text) {
        trace("INFO", "state", text);
        runOnUiThread(
                () -> {
                    if (disposed) return;
                    boolean stopping = launcher.poweringOff();
                    state.setText(stopping ? "Powering off" : text);
                    powerOff.setEnabled(launcher.vmActive() && !stopping);
                    if ("Powered off".equals(text)) console.disconnect();
                });
    }

    @Override
    public void trace(String level, String source, String message) {
        diagnostics.append(level, source, message);
    }

    @Override
    public void console(java.io.File socket, Process process) {
        runOnUiThread(
                () -> {
                    if (!disposed) console.connect(socket, process);
                });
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
        if (terminal != null) terminal.dismiss();
        if (console != null) console.dispose();
        if (launcher != null) launcher.close();
        super.onDestroy();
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

    private Button button(String text, Runnable click) {
        Button button = new Button(this);
        button.setText(text);
        button.setAllCaps(false);
        button.setTextColor(TEXT);
        GradientDrawable fill = back(0xff284054, 8);
        button.setBackground(
                new android.graphics.drawable.RippleDrawable(
                        android.content.res.ColorStateList.valueOf(0x3669deb9), fill, null));
        button.setMinHeight(dp(44));
        button.setPadding(dp(13), 0, dp(13), 0);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, dp(44));
        params.setMargins(dp(3), dp(4), dp(3), dp(4));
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
