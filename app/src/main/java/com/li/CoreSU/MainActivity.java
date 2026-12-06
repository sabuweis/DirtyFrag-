package com.li.CoreSU;

import android.content.Context;
import android.content.ComponentName;
import android.content.ContentValues;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Build;
import android.os.Process;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.text.SpannableString;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.util.Log;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;
import androidx.core.content.res.ResourcesCompat;

import androidx.appcompat.app.AppCompatActivity;

import com.li.CoreSU.databinding.ActivityMainBinding;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

public class MainActivity extends AppCompatActivity implements IReporter {

    private static final String TAG = "dfroot";

    private ActivityMainBinding binding;
    private final Handler mMain = new Handler(Looper.getMainLooper());
    private final Executor mExec = Executors.newSingleThreadExecutor();
    private final StringBuilder logBuffer = new StringBuilder();
    private File lastLogFile;
    private boolean running;
    private boolean runArmed;
    private boolean advancedLog;
    private boolean expertMode;
    private String exploitPhase = "";
    private int cleanupSteps;
    private float seg1;
    private VersionPillSpan pillSpan;
    /** Guards the expert switch while applyExpertMode() syncs it. */
    private boolean expertRefresh;
    private TextView titleView;
    private boolean moduleRefresh;
    /** Guards the vr listeners while their controls are being populated. */
    private boolean vrRefresh;

    /** Device-protected storage context: bootstrap.c reads its prefs from
     *  /data/user_de/0/com.li.CoreSU/, so every pref the exploit depends on must live
     *  there, not in credential-protected storage. */
    private Context mDeCtx;
    /** Package name of the SU manager whose libksud.so gets staged, or null. */
    private String suManagerPkg;
    private CharSequence suManagerLabel;
    /** A failed run locks the Run button until reboot (page-cache patch). */
    private boolean failedRun;
    /** Raw "***FAILED***: ..." text from the exploit, used for the failure log. */
    private String lastFailReason;

    @Override
    public void report(String msg) {
        Log.i(TAG, msg.trim());
        mMain.post(() -> {
            // Drive the two-step progress bar from the raw (unfiltered) lines.
            for (String line : msg.split("\n", -1)) {
                driveProgress(line.trim());
            }
            for (String line : msg.split("\n", -1)) {
                String t = line.trim();
                // Skip empty lines to keep the log compact.
                if (t.isEmpty()) {
                    continue;
                }
                // Drop byte-progress counters ("0 ?", "512 ?", ...).
                if (t.matches("\\d+\\s*(\\u2026|\\.{3})?")) {
                    continue;
                }
                // Drop internal patch/hook details and raw result markers: the
                // app renders its own SETUP/EXPLOIT/INIT/CLEANUP headers and
                // synthesizes a single failure line instead of the raw one.
                if (t.contains("hook=") || t.equals("ksud start: SUCCESS")
                        || t.contains("ERROR - ")) {
                    continue;
                }
                // Strip hex file offsets: ".../libc.so+0x6e8b0" -> ".../libc.so"
                t = t.replaceAll("\\+0x[0-9a-fA-F]+$", "");
                t = stripHeader(t);
                appendLog(zhVr(t));
            }
            binding.outputScroll.post(() -> binding.outputScroll.fullScroll(View.FOCUS_DOWN));
        });
    }

    /** Raw native vr lines -> Chinese. Everything else passes through: the
     *  rest of the log is still the vanilla English DFRoot text. */
    private static String zhVr(String t) {
        switch (t) {
            case "vr: sys_exit probe disarmed (funcs = NULL)":
                return "✓ vr 探针已拆除（funcs = NULL）";
            case "vr: auto-resolve ok":
                return "✓ vr 偏移已自动解析（内核 BTF）";
            case "vr funcs offset: auto-resolve (kernel BTF)":
                return "vr 偏移：自动解析（内核 BTF）";
        }
        if (t.startsWith("vr funcs offset: "))
            return "vr 偏移：" + t.substring("vr funcs offset: ".length());
        if (t.startsWith("vr: cfg patched (auto-resolve)"))
            return "✓ vr 配置已写入（自动解析模式）";
        if (t.startsWith("vr: cfg patched (funcs offset provided)"))
            return "✓ vr 配置已写入（手动偏移）";
        if (t.startsWith("vr: WARNING - ko has no vr config slot"))
            return "⚠ 模块内无 vr 配置槽，vr 拆除已跳过（需重编 ko）";
        return t;
    }

    /** Raw "ERROR - <reason>" text -> Chinese one-line cause. Non-vr reasons
     *  stay in their original English wording. */
    private static String zhFailReason(String raw) {
        String r = raw == null ? "" : raw.trim();
        if (r.contains("disarm failed") || r.contains("auto-resolve failed"))
            return "vr 探针拆除失败（自动解析未成功或偏移不匹配），已中止提权";
        if (r.contains("root chain aborted"))
            return "vr 探针拆除失败，提权链已中止（探针仍生效）";
        return r;
    }

    /** Slides the execution terminal up. Mirrors SukiSU/LSPrivilege practice:
     *  the sheet owns the progress bar, the timestamp and the log, so Home stays
     *  the read-only card it is supposed to be. */
    private void openLogSheet() {
        if (binding == null || binding.logSheet == null
                || binding.logSheet.getVisibility() == View.VISIBLE) return;
        binding.logSheet.setVisibility(View.VISIBLE);
        final View panel = binding.logSheet.getChildAt(1);
        binding.logSheetScrim.setAlpha(0f);
        binding.logSheetScrim.animate().alpha(1f).setDuration(160).start();
        panel.post(() -> {
            panel.setTranslationY(panel.getHeight());
            panel.animate().translationY(0f).setDuration(240)
                    .setInterpolator(new android.view.animation.DecelerateInterpolator())
                    .start();
        });
        updateLogStamp();
        scrollLogToEnd();
    }

    /** LSPrivilege disables the sheet's close action while running (allowDismiss
     *  = executionSheetDismissible). Mirror that: grey the glyph, ignore taps. */
    private void syncLogCloseEnabled() {
        if (binding == null || binding.btnLogClose == null) return;
        binding.btnLogClose.setAlpha(running ? 0.35f : 1f);
        binding.btnLogClose.setEnabled(!running);
    }

    private void closeLogSheet() {
        if (binding == null || binding.logSheet == null) return;
        // A run in flight must not be dismissed: the only copy of the log is
        // being written into it.
        if (running) return;
        final View panel = binding.logSheet.getChildAt(1);
        binding.logSheetScrim.animate().alpha(0f).setDuration(140).start();
        panel.animate().translationY(panel.getHeight()).setDuration(180)
                .withEndAction(() -> binding.logSheet.setVisibility(View.GONE)).start();
    }

    private void scrollLogToEnd() {
        if (binding == null || binding.outputScroll == null) return;
        binding.outputScroll.post(() -> binding.outputScroll.fullScroll(View.FOCUS_DOWN));
    }

    /** Header of the terminal: clock plus the same percent the first bar shows. */
    private void updateLogStamp() {
        if (binding == null || binding.tvLogStamp == null) return;
        String clock = new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US)
                .format(new java.util.Date());
        binding.tvLogStamp.setText(clock + "  \u00b7  " + Math.round(seg1 * 100) + "%");
    }

    private void appendLog(String line) {
        binding.outputView.append(styleLogLine(line));
        binding.outputView.append("\n");
        logBuffer.append(line).append('\n');
        saveLog();
        scrollLogToEnd();
        updateLogStamp();
    }

    /** Translates raw native log lines into two-step progress-bar states.
     *  STRICTLY LINEAR: seg 1 (the exploit run) climbs to 100% and only then does seg 2
     *  (verification) start climbing. The two bars never move at the same time.
     *  Seg 1 tracks setup + file patching + the hook firing; seg 2 tracks the bootstrap,
     *  which reports progress by touching /dev/dfm* nodes that exp.c polls for 70 seconds. */
    private void driveProgress(String t) {
        if (t.isEmpty()) return;
        // v4.0 marker table: a failure is reported as "<stage>: ERROR - <reason>".
        int err = t.indexOf("ERROR - ");
        if (err >= 0) {
            lastFailReason = t.substring(err + "ERROR - ".length()).trim();
        }
        switch (t) {
            case "=== setup ===":
                exploitPhase = "setup";
                setSeg1(0.05f);
                break;
            case "=== exploit (patching files) ===":
                exploitPhase = "exploit";
                setSeg1(0.15f);
                break;
            case "=== init  ===":
                // The run bar is nearly done; the verification bar stays EMPTY until the
                // module is actually in and the exploit bar has read 100%.
                exploitPhase = "init";
                setSeg1(0.98f);
                break;
            case "=== cleanup ===":
                exploitPhase = "cleanup";
                cleanupSteps = 0;
                break;
            default:
                break;
        }
        if (exploitPhase.equals("setup") && t.startsWith("found ko_target:")) {
            setSeg1(0.10f);
        }
        if (exploitPhase.equals("exploit")) {
            if (t.startsWith("patch: crash_dump64")) {
                setSeg1(0.30f);
            } else if (t.contains("<- dfroot.ko")) {
                setSeg1(0.50f);
            } else if (t.startsWith("Finding symbol offsets")) {
                setSeg1(0.60f);
            } else if (t.contains("<- shellcode")) {
                setSeg1(0.75f);
            } else if (t.contains("<- trampoline")) {
                setSeg1(0.90f);
            } else if (t.startsWith("Triggering hook")) {
                setSeg1(0.95f);
            }
        }
        // Run bar finishes here - the module is in, nothing left to patch.
        if (t.startsWith("libc++: loading custom module")) {
            setSeg1(1f);
        }
        // Verification bar: one step per bootstrap marker (see exp.c markers[]).
        // v4.0 renamed every marker and dropped the "env adopted" / "partitions set
        // ro" confirmations, so these steps are re-keyed to the new table.
        if (t.startsWith("kernel module: launching bootstrap")) {
            setSeg2(0.14f, "校验中", Palette.INK);
        }
        // W1c runs between the module load and the bootstrap handoff: the
        // probe is disarmed (or auto-resolved) before anything fresh-root is
        // spawned, so it belongs on the verification bar right after dfm0.
        if (t.startsWith("vr: sys_exit probe disarmed")
                || t.startsWith("vr: auto-resolve ok")) {
            setSeg2(0.20f, "校验中", Palette.INK);
        }
        if (t.startsWith("bootstrap: loading app preferences file")) {
            setSeg2(0.28f, "校验中", Palette.INK);
        }
        if (t.startsWith("bootstrap: cloning zygote env")
                || t.startsWith("bootstrap: WARNING - clone zygote env failed")) {
            setSeg2(0.42f, "校验中", Palette.INK);
        }
        if (t.startsWith("bootstrap: setting partitions ro")
                || t.startsWith("bootstrap: WARNING - set partitions ro failed")) {
            setSeg2(0.57f, "校验中", Palette.INK);
        }
        if (t.startsWith("bootstrap: disabling ksu modules")) {
            setSeg2(0.71f, "校验中", Palette.INK);
        }
        if (t.startsWith("bootstrap: starting SU daemon")) {
            setSeg2(0.85f, "校验中", Palette.INK);
        }
        if (t.equals("ksud start: SUCCESS")) {
            setSeg1(1f);
            setSeg2(1f, "完成", Palette.INK);
        }
        if (exploitPhase.equals("cleanup") && t.startsWith("restoring")) {
            cleanupSteps++;
        }
    }

    private void setSeg1(float p) {
        seg1 = p;
        binding.twoStep.setSeg1(p, Math.round(p * 100) + "%");
        updateLogStamp();
    }

    private void setSeg2(float p, String label, int color) {
        binding.twoStep.setSeg2(p, label, color);
    }

    /** Visibility of log / share button / progress bar, composed from the
     *  advanced-log setting and whether any run data exists. The log block
     *  needs the switch; the share circle does not - a finished run can always
     *  be saved. */
    private void updateLogVisibility() {
        boolean hasRun = logBuffer.length() > 0
                || (lastLogFile != null && lastLogFile.exists());
        binding.outputScroll.setVisibility(View.VISIBLE);
        // Share circle: any FINISHED run, advanced log on or off. Still hidden
        // while a run is in flight (the log is being written) and shown for a
        // saved log from a previous boot, which is finished by definition.
        // Progress bar is the simple status: always visible.
    }

    /** "=== setup ===" -> "SETUP"; "=== exploit (patching files) ===" ->
     *  "PATCHING"; "=== exploit failed: x ===" -> "EXPLOIT FAILED: X". */
    private static String stripHeader(String t) {
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("^===\\s*(.*?)\\s*===$").matcher(t);
        if (!m.matches()) return t;
        String h = m.group(1).toUpperCase();
        // The native binary still prints "=== exploit (patching files) ===";
        // the UI shows the short form.
        if (h.equals("EXPLOIT (PATCHING FILES)")) return "PATCHING";
        return h;
    }

    /** The log's first line. Deliberately generic: the device banner that
     *  ExploitRunner prints immediately below it already carries manufacturer,
     *  model, Android version, patch level and kernel version, so the old
     *  model-prefixed firmware token ("S931BXXU1AYB2") was redundant noise. */
    private static final String LOG_HEADER = "SYSTEM";

    /** Header lines render big, white and bold; the rest is dimmed. */
    private boolean isHeader(String line) {
        return line.equals("SETUP") || line.equals("PATCHING")
                || line.equals("EXPLOIT (PATCHING FILES)")
                || line.equals("INIT") || line.equals("CLEANUP")
                || line.startsWith("EXPLOIT FAILED")
                || line.equals(LOG_HEADER);
    }

    /** Header lines render big, white and bold; the rest is dimmed. */
    private CharSequence styleLogLine(String line) {
        SpannableString ss = new SpannableString(line);
        if (isHeader(line)) {
            ss.setSpan(new StyleSpan(Typeface.BOLD), 0, line.length(), 0);
            ss.setSpan(new RelativeSizeSpan(1.3f), 0, line.length(), 0);
            ss.setSpan(new ForegroundColorSpan(Palette.INK), 0, line.length(), 0);
        } else {
            ss.setSpan(new ForegroundColorSpan(Palette.SUB), 0, line.length(), 0);
        }
        return ss;
    }

    private void saveLog() {
        try (FileOutputStream out = new FileOutputStream(lastLogFile)) {
            out.write(logBuffer.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch (IOException ignored) {
        }
        // Remember which boot this log came from - it is invalidated on reboot.
        createDeviceProtectedStorageContext()
                .getSharedPreferences("dfroot", MODE_PRIVATE)
                .edit().putInt("log_boot_count", bootCount()).apply();
    }

    private int bootCount() {
        try {
            return android.provider.Settings.Global.getInt(getContentResolver(),
                    android.provider.Settings.Global.BOOT_COUNT, -1);
        } catch (Exception e) {
            return -1;
        }
    }

    private String readLastLog() {
        if (lastLogFile == null || !lastLogFile.exists()) return "";
        try (java.io.FileInputStream in = new java.io.FileInputStream(lastLogFile);
             java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            for (int n; (n = in.read(buf)) != -1; ) bos.write(buf, 0, n);
            String log = bos.toString(java.nio.charset.StandardCharsets.UTF_8.name()).trim();
            // Normalize exploit-result headers to lowercase (older runs saved
            // them uppercase); the file gets rewritten on next save.
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("(===\\s*exploit\\s+(?:success|failed[^=]*)\\s*===)",
                            java.util.regex.Pattern.CASE_INSENSITIVE)
                    .matcher(log);
            StringBuilder sb = new StringBuilder();
            while (m.find()) m.appendReplacement(sb, java.util.regex.Matcher
                    .quoteReplacement(m.group().toLowerCase()));
            m.appendTail(sb);
            return sb.toString();
        } catch (IOException e) {
            return "";
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        mDeCtx = createDeviceProtectedStorageContext();
        LicenseCache.init(this);
        // 首次启动：请求 MANAGE_EXTERNAL_STORAGE；已授权则清理旧分身
        mExec.execute(() -> {
            if (!ExternalCache.hasPermission(this)) {
                mMain.post(() -> ExternalCache.requestPermission(this));
            } else {
                ExternalCache.cleanupClones();
            }
        });
        binding = ActivityMainBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());

        // Version tag flowing right after the header title.
        SpannableString title = new SpannableString(
                getString(R.string.app_name) + "  " + getString(R.string.version_pill));
        pillSpan = new VersionPillSpan(0.45f);
        title.setSpan(pillSpan, title.length() - 4, title.length(),
                SpannableString.SPAN_EXCLUSIVE_EXCLUSIVE);
        // LargeFlexibleTopAppBar owns the title: the toolbar is pinned underneath
        // and carries none, so the text scales between 28sp and 22sp on scroll.
        if (binding.collapsingBar != null) binding.collapsingBar.setTitle(title);
        // NOTE: no setSupportActionBar() - it makes the ActionBar delegate draw
        // the title and ignore the toolbar's titleTextAppearance (breaks bold).
        // The toolbar renders its own title via app:titleTextAppearance.

        // D2 vault status (Samsung VaultKeeper): Odin flashing allowed or
        // locked. Read-only; non-Samsung devices show "not available".

        // SU Manager card: upstream 3.2 deleted the bundled assets/ksud, so the
        // exploit stages libksud.so out of the chosen manager's
        // nativeLibraryDir and refuses to run without one. Only apps that
        // actually ship that library are offered.
        loadSuManagerPref();
        binding.rowSuManager.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            showSuManagerPopup();
        });

        // KSU modules toggle: since 3.2 this is a plain preference, not a root
        // operation. bootstrap.c reads disable_modules and touches a `disable`
        // flag file in every installed module before ksud runs, so the toggle
        // works before the device is rooted and applies on the next root.
        moduleRefresh = true;
        binding.switchModules.setChecked(!mDeCtx.getSharedPreferences("dfroot", MODE_PRIVATE)
                .getBoolean("disable_modules", false));
        moduleRefresh = false;
        binding.modulesSubtitle.setText(binding.switchModules.isChecked()
                ? "已启用 · 下次提权生效"
                : "已禁用 · 提权时不加载模块");
        binding.switchModules.setOnCheckedChangeListener((btn, on) -> {
            if (moduleRefresh) return;
            btn.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            applyModuleState(on);
        });

        // ---- Vr disarm (W1c): toggle + funcs offset input ----------------
        // The offset is device-specific (vivo's tracepoint carries an extra
        // probestub member, so funcs sits at 0x48, not mainline's 0x40).
        // Auto mode lets the ko resolve it from the kernel's own BTF, which is
        // the only per-device ground truth - the manual field is a fallback.
        vrRefresh = true;
        SharedPreferences vrSp = mDeCtx.getSharedPreferences("dfroot", MODE_PRIVATE);
        binding.switchVr.setChecked(vrSp.getBoolean("vr_disarm", false));
        binding.vrOffsetInput.setText(vrSp.getString("vr_off", ""));
        binding.switchVrAuto.setChecked(vrSp.getBoolean("vr_auto", true));
        applyVrState(binding.switchVr.isChecked(), false);
        vrRefresh = false;
        binding.switchVr.setOnCheckedChangeListener((btn, on) -> {
            if (vrRefresh) return;
            btn.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            applyVrState(on, true);
        });
        binding.switchVrAuto.setOnCheckedChangeListener((btn, on) -> {
            if (vrRefresh) return;
            btn.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            applyVrAuto(on);
        });
        binding.vrOffsetInput.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {
                if (!vrRefresh) saveVrOffset(s.toString());
            }
            @Override public void afterTextChanged(android.text.Editable s) {}
        });

        // Force real bold (wght 700) One UI Sans on the toolbar title TextView.
        binding.toolbar.post(() -> {
            Typeface base = ResourcesCompat.getFont(this, R.font.inter_vf);
            if (base == null) return;
            Typeface bold = Typeface.create(base, 700, false);
            for (int i = 0; i < binding.toolbar.getChildCount(); i++) {
                View child = binding.toolbar.getChildAt(i);
                if (child instanceof TextView) {
                    titleView = (TextView) child;
                    titleView.setTypeface(bold);
                    titleView.setOnClickListener(null);
                }
            }
        });

        if (new File("/dev/df").exists()) {
            setRootedState();
        }

        // Show the log from the last run, if any. No run yet -> log hidden.
        // A log saved before the current boot is stale: delete it so a reboot
        // always starts with a clean screen (log + share icon hidden).
        lastLogFile = new File(createDeviceProtectedStorageContext().getFilesDir(), "last_run.log");
        int savedBoot = createDeviceProtectedStorageContext()
                .getSharedPreferences("dfroot", MODE_PRIVATE).getInt("log_boot_count", -1);
        if (lastLogFile.exists() && savedBoot != bootCount()) {
            lastLogFile.delete();
            createDeviceProtectedStorageContext()
                    .getSharedPreferences("dfroot", MODE_PRIVATE)
                    .edit().putBoolean("last_run_success", false).apply();
        }
        String last = readLastLog();
        boolean hasLastLog = !last.isEmpty();
        if (hasLastLog) {
            appendLog(LOG_HEADER);
            for (String l : last.split("\n")) {
                String t = stripHeader(l.trim());
                // Skip stale headers, old result lines and duplicate header lines.
                if (t.isEmpty()
                        || t.equals("LAST RUN")
                        || t.equals("EXPLOIT SUCCESS")
                        || t.equals(LOG_HEADER)) {
                    continue;
                }
                appendLog(t);
            }
        }

        // Advanced log toggle: full log vs. simple status (progress bar only).
        advancedLog = createDeviceProtectedStorageContext()
                .getSharedPreferences("dfroot", MODE_PRIVATE)
                .getBoolean("advanced_log", false);
        binding.switchAdvancedLog.setChecked(advancedLog);
        binding.switchAdvancedLog.setOnCheckedChangeListener((btn, checked) -> {
            advancedLog = checked;
            createDeviceProtectedStorageContext()
                    .getSharedPreferences("dfroot", MODE_PRIVATE)
                    .edit().putBoolean("advanced_log", checked).apply();
            updateLogVisibility();
        });
        updateLogVisibility();

        // Restore the simple status for the current state: rooted device or a
        // successful last run -> 100% + Verified; failed run -> Failed.
        boolean rootedNow = new File("/dev/df").exists();
        boolean lastSuccess = hasLastLog
                && createDeviceProtectedStorageContext()
                        .getSharedPreferences("dfroot", MODE_PRIVATE)
                        .getBoolean("last_run_success", false);
        boolean lastFailed = hasLastLog
                && last.toLowerCase().contains("=== exploit failed");
        if (rootedNow || lastSuccess) {
            binding.twoStep.setSeg1(1f, "100%");
            binding.twoStep.setSeg2(1f, "完成", Palette.INK);
        } else if (lastFailed) {
            setFailedState();
        }

        // SukiSU-style status pill: it is the primary affordance on the home
        // page, so a tap goes through btnRun and keeps the two-step confirm.
        if (binding.statusPill != null) {
            binding.statusPill.setOnClickListener(v -> {
                if (binding.btnRun != null && binding.btnRun.isEnabled()) binding.btnRun.performClick();
            });
        }
        binding.btnRun.setOnClickListener(v -> {
            if (running) return;
            // Two-tap confirmation: first tap arms ("再点一次确认"), second runs.
            if (!runArmed) {
                runArmed = true;
                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                binding.btnRun.setText("再点一次确认");
                return;
            }
            runArmed = false;
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            running = true;
            renderSuCard();
            binding.btnRun.setEnabled(false);
            binding.btnRun.setText("提权中");
            // Same dark greyed-out styling as the Rooted state.
            binding.btnRun.setTextColor(Palette.SUB);
            binding.btnRun.setBackgroundTintList(ColorStateList.valueOf(Palette.TRACK_OFF));
            ((com.google.android.material.button.MaterialButton) binding.btnRun)
                    .setStrokeColor(ColorStateList.valueOf(Palette.TRACK_OFF));
            binding.outputView.setText("");
            logBuffer.setLength(0);
            if (lastLogFile.exists()) lastLogFile.delete();
            createDeviceProtectedStorageContext()
                    .getSharedPreferences("dfroot", MODE_PRIVATE)
                    .edit().putBoolean("last_run_success", false).apply();
            appendLog(LOG_HEADER);
            binding.twoStep.reset();
            updateLogVisibility();
            openLogSheet();
            mExec.execute(this::runExploit);
        });

        // Terminal sheet controls.
        if (binding.btnLogClose != null) binding.btnLogClose.setOnClickListener(v -> closeLogSheet());
        if (binding.logSheetScrim != null) binding.logSheetScrim.setOnClickListener(v -> closeLogSheet());
        if (binding.btnLogCopy != null) {
            binding.btnLogCopy.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                android.content.ClipboardManager cm =
                        (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("log", logBuffer.toString()));
                    android.widget.Toast.makeText(this, "日志已复制", android.widget.Toast.LENGTH_SHORT).show();
                }
            });
        }
        // Tapping the hero card on an already-working device reopens the terminal
        // so the last run's log is still reachable.
        if (binding.managerSheetScrim != null) {
            binding.managerSheetScrim.setOnClickListener(v -> closeManagerSheet());
        }
        if (binding.cardStatus != null) {
            binding.cardStatus.setOnClickListener(v -> {
                if (new File("/dev/df").exists() || logBuffer.length() > 0) openLogSheet();
            });
        }

        // Subtle push-in + keyboard-tap haptic on the run button.
        binding.btnRun.setOnTouchListener((v, ev) -> {
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                    v.animate().scaleX(0.96f).scaleY(0.96f).setDuration(80).start();
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    v.animate().scaleX(1f).scaleY(1f).setDuration(120).start();
                    break;
                default:
                    break;
            }
            return false;
        });

        setupShell();

        ComponentName bootReceiver = new ComponentName(this, BootReceiver.class);
        int state = getPackageManager().getComponentEnabledSetting(bootReceiver);
        boolean bootEnabled = state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED;
        binding.switchBootStart.setChecked(bootEnabled);
        binding.switchBootStart.setOnCheckedChangeListener((btn, checked) -> {
            getPackageManager().setComponentEnabledSetting(bootReceiver,
                checked ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                        : PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP);
            binding.switchAutoSoftReboot.setEnabled(checked);
        });

        boolean autoSoftReboot = createDeviceProtectedStorageContext()
                .getSharedPreferences("dfroot", MODE_PRIVATE)
                .getBoolean("auto_soft_reboot", false);
        binding.switchAutoSoftReboot.setChecked(autoSoftReboot);
        binding.switchAutoSoftReboot.setEnabled(bootEnabled);
        binding.switchAutoSoftReboot.setOnCheckedChangeListener((btn, checked) ->
            createDeviceProtectedStorageContext()
                .getSharedPreferences("dfroot", MODE_PRIVATE)
                .edit().putBoolean("auto_soft_reboot", checked).apply());

        // Expert mode gates the autorun card: locked until toggled in the menu.
        expertMode = createDeviceProtectedStorageContext()
                .getSharedPreferences("dfroot", MODE_PRIVATE)
                .getBoolean("expert_mode", false);
        applyExpertMode();

        // Run stays locked until an SU manager is selected (and, after a failed
        // run, until the device has been rebooted).
        if(!LicenseGate.isGranted()){
            binding.btnRun.setEnabled(false);
            binding.btnRun.setText("需要卡密");
            binding.getRoot().post(this::tryAutoFillOrShowGate);
        } else {
            startRemainingTimer();
        }
        updateRunButton();
    }


    private void tryAutoFillOrShowGate(){
        mExec.execute(() -> {
            // 优先读外部缓存（清 app data 后仍存在）
            String cardKey = null;
            ExternalCache.Entry ext = ExternalCache.read(this);
            if (ext != null) cardKey = ext.cardKey;
            // 回退内部缓存
            if (cardKey == null) {
                LicenseCache.Entry e = LicenseCache.read();
                if (e != null) cardKey = e.cardKey;
            }
            if (cardKey != null) {
                long ntscNow = NtscTimeClient.fetch();
                if (ntscNow > 0) {
                    CardKeyManager.V v = CardKeyManager.verify(this, cardKey, ntscNow);
                    if (v.r == CardKeyManager.R.OK) {
                        LicenseGate.grant(v.exp, ntscNow);
                        mMain.post(() -> { updateRunButton(); startRemainingTimer(); });
                        return;
                    } else if (v.r == CardKeyManager.R.EXPIRED) {
                        LicenseCache.clear();
                        ExternalCache.clear(this);
                    }
                }
            }
            mMain.post(this::showLicenseGate);
        });
    }

    private final Handler mTickHandler = new Handler(Looper.getMainLooper());
    private long ntscBaseMs = 0;
    private long elapsedBaseMs = 0;
    private final Runnable mTickRunnable = new Runnable(){
        @Override public void run(){
            updateRemaining();
            mTickHandler.postDelayed(this, 30000);
        }
    };

    private void startRemainingTimer(){
        mTickHandler.removeCallbacks(mTickRunnable);
        mTickHandler.post(mTickRunnable);
    }

    private void updateRemaining(){
        if(binding == null || binding.tvRemaining == null) return;
        if(!LicenseGate.isGranted()){ binding.tvRemaining.setText(""); return; }
        if(ntscBaseMs == 0){
            new Thread(() -> {
                long t = NtscTimeClient.fetch();
                if(t > 0){
                    ntscBaseMs = t;
                    elapsedBaseMs = android.os.SystemClock.elapsedRealtime();
                    mTickHandler.post(this::updateRemaining);
                }
            }).start();
            return;
        }
        long elapsedNow = android.os.SystemClock.elapsedRealtime();
        long estimatedNtsc = ntscBaseMs + (elapsedNow - elapsedBaseMs);
        long expire = LicenseGate.expireMs();
        if(expire <= 0){ binding.tvRemaining.setText(""); return; }
        long remain = expire - estimatedNtsc;
        if(remain <= 0){
            binding.tvRemaining.setText("卡密已过期");
            LicenseGate.reset();
            binding.btnRun.setEnabled(false);
            binding.btnRun.setText("需要卡密");
            binding.btnRun.setTextColor(Palette.SUB);
            binding.btnRun.setBackgroundTintList(ColorStateList.valueOf(Palette.TRACK_OFF));
            ((com.google.android.material.button.MaterialButton) binding.btnRun)
                    .setStrokeColor(ColorStateList.valueOf(Palette.TRACK_OFF));
            return;
        }
        // 同步时间基准给 LicenseGate
        LicenseGate.updateTimeBase(ntscBaseMs, elapsedBaseMs);
        long h = remain / 3600000L;
        long m = (remain % 3600000L) / 60000L;
        binding.tvRemaining.setText(String.format(java.util.Locale.CHINA, "剩余 %d小时%d分钟", h, m));
    }

    private void showLicenseGate(){
        LicenseDialogFragment d=new LicenseDialogFragment();
        d.setCancelable(false);
        d.setCB(()->runOnUiThread(()->{updateRunButton();loadSuManagerPref();startRemainingTimer();}));
        d.show(getSupportFragmentManager(),"license");
    }

    @Override public void onBackPressed(){
        if(!LicenseGate.isGranted())return;
        super.onBackPressed();
    }

    /** Expert mode off: the autorun card is inaccessible - greyed text and
     *  disabled toggles, titles suffixed with (Expert). */
    private void applyExpertMode() {
        boolean ok = expertMode;
        if (binding.switchExpert != null && binding.switchExpert.isChecked() != ok) {
            expertRefresh = true;
            binding.switchExpert.setChecked(ok);
            expertRefresh = false;
        }
        binding.tvAutorunTitle.setText(ok ? "开机自启" : "开机自启（专家）");
        binding.tvRebootTitle.setText(ok ? "自动重启" : "自动重启（专家）");
        binding.tvAutorunTitle.setTextColor(ok ? Palette.INK : Palette.SUB);
        binding.tvAutorunDesc.setTextColor(ok ? Palette.SUB : Palette.FAINT);
        binding.tvRebootTitle.setTextColor(ok ? Palette.INK : Palette.SUB);
        binding.tvRebootDesc.setTextColor(ok ? Palette.SUB : Palette.FAINT);
        binding.switchBootStart.setEnabled(ok);
        binding.switchAutoSoftReboot.setEnabled(ok
                && binding.switchBootStart.isChecked());

        // The Vr probe card is the other expert-only surface: gate its switches and
        // let applyVrState() recompute whether the manual offset field may be typed in.
        binding.cardVr.setAlpha(ok ? 1f : 0.55f);
        binding.switchVr.setEnabled(ok);
        binding.switchVrAuto.setEnabled(ok && binding.switchVr.isChecked());
        applyVrState(binding.switchVr.isChecked(), false);
    }


    // =====================================================================
    //  Shell: glass tabs, settings page, frosted cards
    // =====================================================================

    /** Wires the bottom bar, the settings page and the in-card action button.
     *  Everything visual lives here so the exploit flow above stays untouched. */
    private void setupShell() {
        binding.bottomBar.setOnTabSelectedListener(this::showTab);
        binding.bottomBar.select(0, false);
        showTab(0);
        binding.tvAbout.setText(buildAboutText());

        // ---- in-card trigger -------------------------------------------

        // ---- appearance: accent ----------------------------------------
        TextView[] accentChips = {binding.chipAccent0, binding.chipAccent1,
                binding.chipAccent2, binding.chipAccent3};
        for (int i = 0; i < accentChips.length; i++) {
            final int idx = i;
            accentChips[i].setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                Palette.setAccentIndex(this, idx);
                applyPalette();
            });
        }

        // ---- appearance: floating bottom bar ---------------------------
        // settings_floating_bottom_bar: off = the plain docked bar (the original
        // default), on = the Apple style floating capsule.
        binding.switchFloating.setChecked(Palette.floatingBar(this));
        binding.switchFloating.setOnCheckedChangeListener((b, on) -> {
            b.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            Palette.setFloatingBar(this, on);
            applyFloatingBar();
            refreshGlassRow();
        });
        // ---- appearance: liquid glass switch + card opacity slider -----
        // settings_enable_glass + settings_card_background_alpha: a switch and a
        // percent slider, exactly like SukiSU. No invented presets.
        binding.switchGlass.setChecked(Palette.glassEnabled(this));
        binding.switchGlass.setOnCheckedChangeListener((b, on) -> {
            b.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            Palette.setGlassEnabled(this, on);
            applyPalette();
        });
        binding.sliderCardAlpha.setValue(Palette.cardAlphaPercent(this));
        binding.sliderCardAlpha.addOnChangeListener((slider, value, fromUser) -> {
            Palette.setCardAlphaPercent(this, Math.round(value));
            refreshGlassRow();
            binding.getRoot().invalidate();
            binding.backdrop.invalidate();
        });

        // ---- motion ----------------------------------------------------

        // ---- expert mode (moved out of the old overflow menu) ----------
        binding.switchExpert.setChecked(expertMode);
        binding.switchExpert.setOnCheckedChangeListener((b, on) -> {
            if (expertRefresh) return;
            b.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            expertMode = on;
            mDeCtx.getSharedPreferences("dfroot", MODE_PRIVATE)
                    .edit().putBoolean("expert_mode", on).apply();
            applyExpertMode();
        });

        // ---- remove KSU/KSUD (moved out of the old overflow menu) ------
        final int[] taps = {0};
        binding.rowRemoveKsu.setOnClickListener(v -> {
            if (suManagerPkg == null) {
                Toast.makeText(this, "还没有选择管理器", Toast.LENGTH_SHORT).show();
                return;
            }
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            taps[0]++;
            if (taps[0] == 1) {
                binding.rmTitle.setText("确定要移除？");
                binding.rmSub.setText("再点 2 次");
                return;
            }
            if (taps[0] == 2) {
                binding.rmTitle.setText("点最后一次");
                binding.rmSub.setText("再点 1 次");
                return;
            }
            taps[0] = 0;
            binding.rmTitle.setText("移除 KSU / KSUD");
            binding.rmSub.setText("连点 3 次确认 · 会卸载所选管理器");
            // Deliberately not `ksud uninstall`: it force-flashes a stored boot
            // image when a backup exists and reboots after five seconds. The
            // kernel side here is a page-cache patch that a plain reboot clears,
            // so removing the manager app is the whole job.
            try {
                Intent un = new Intent(Intent.ACTION_DELETE,
                        Uri.fromParts("package", suManagerPkg, null));
                un.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(un);
            } catch (Exception e) {
                Toast.makeText(this, "唤不起卸载界面", Toast.LENGTH_SHORT).show();
            }
        });

        // Edge-to-edge (targetSdk 37): a single owner for window insets, so the
        // glass bar and the action pill never end up under the system bars.
        final float dens = getResources().getDisplayMetrics().density;
        final int contentInset = Math.round(88 * dens);
        binding.getRoot().setOnApplyWindowInsetsListener((v, ins) -> {
            android.graphics.Insets bars = ins.getInsets(
                    android.view.WindowInsets.Type.systemBars());
            binding.homeContainer.setPadding(0, bars.top, 0, contentInset + bars.bottom);
            binding.settingsScroll.setPadding(0, bars.top, 0, contentInset + bars.bottom);
            android.view.ViewGroup.MarginLayoutParams lp =
                    (android.view.ViewGroup.MarginLayoutParams)
                            binding.bottomBar.getLayoutParams();
            int want = Math.round(18 * dens) + bars.bottom;
            if (lp.bottomMargin != want) {
                lp.bottomMargin = want;
                binding.bottomBar.setLayoutParams(lp);
            }
            return ins;
        });
        binding.getRoot().requestApplyInsets();

        applyPalette();
    }

    /** Re-paints everything that depends on the accent / backdrop / glass knobs. */
    private void applyPalette() {
        binding.backdrop.onPaletteChanged();
        binding.backdrop.invalidate();
        binding.bottomBar.select(binding.bottomBar.getSelectedTab(), false);
        applyFloatingBar();
        refreshChips();
        refreshGlassRow();
        refreshTintedWidgets();
        binding.getRoot().invalidate();
        renderSuCard();
        updateRunButton();
    }

    /** Keeps the accent-dependent widgets (title pill, switches, bar) in step. */
    private void refreshTintedWidgets() {
        OneUiSwitch[] switches = {binding.switchBootStart, binding.switchAutoSoftReboot,
                binding.switchModules, binding.switchVr, binding.switchVrAuto,
                binding.switchAdvancedLog, binding.switchExpert, binding.switchFloating,
                binding.switchGlass};
        for (OneUiSwitch sw : switches) {
            if (sw != null) sw.refreshColors();
        }
        if (binding.twoStep != null) binding.twoStep.refreshColors();
        if (pillSpan != null) {
            pillSpan.setColors(Palette.SAKURA_CONT, Palette.accentDeep(this));
            SpannableString t = new SpannableString(
                    getString(R.string.app_name) + "  " + getString(R.string.version_pill));
            t.setSpan(pillSpan, t.length() - 4, t.length(),
                    SpannableString.SPAN_EXCLUSIVE_EXCLUSIVE);
            if (binding.collapsingBar != null) binding.collapsingBar.setTitle(t);
        }
        tintIconChips(binding.getRoot());
    }

    /** Keeps every icon chip in step with the chosen accent. */
    private void tintIconChips(android.view.View v) {
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) tintIconChips(g.getChildAt(i));
        } else if (v instanceof android.widget.ImageView) {
            android.graphics.drawable.Drawable bg = v.getBackground();
            if (bg != null) bg.setTint((Palette.accent(this) & 0x00FFFFFF) | 0x22000000);
        }
    }

    /** Applies the docked/floating switch to the bar itself: margins collapse to
     *  zero and the capsule loses its radius when it is docked. */
    private void applyFloatingBar() {
        boolean f = Palette.floatingBar(this);
        float d = getResources().getDisplayMetrics().density;
        int side = Math.round((f ? 24 : 0) * d);
        int bottom = Math.round((f ? 18 : 0) * d);
        android.view.ViewGroup.LayoutParams raw = binding.bottomBar.getLayoutParams();
        if (raw instanceof android.widget.FrameLayout.LayoutParams) {
            android.widget.FrameLayout.LayoutParams lp = (android.widget.FrameLayout.LayoutParams) raw;
            lp.leftMargin = side;
            lp.rightMargin = side;
            lp.bottomMargin = bottom;
            binding.bottomBar.setLayoutParams(lp);
        }
        binding.bottomBar.invalidate();
    }

    /** Keeps the liquid-glass switch summary and the opacity readout in step
     *  with the stored percent, and tints the slider with the current accent. */
    private void refreshGlassRow() {
        boolean floating = Palette.floatingBar(this);
        boolean glass = Palette.glassEnabled(this);
        if (binding.tvFloatingSub != null) {
            binding.tvFloatingSub.setText(floating
                    ? "Apple 风格悬浮胶囊"
                    : "标准贴底栏（默认）");
        }
        // settings_enable_glass only means anything on the floating bar.
        if (binding.switchGlass != null) {
            binding.switchGlass.setEnabled(floating);
            binding.switchGlass.setAlpha(floating ? 1f : 0.4f);
        }
        if (binding.tvGlassSub != null) {
            binding.tvGlassSub.setText(!floating
                    ? "需要先开启悬浮底栏"
                    : glass ? "启用悬浮底栏的液态玻璃效果"
                            : "关闭 - 底栏退回不透明底色");
        }
        int pct = Palette.cardAlphaPercent(this);
        if (binding.tvCardAlpha != null) binding.tvCardAlpha.setText(pct + "%");
        if (binding.sliderCardAlpha != null) {
            int a = Palette.accent(this);
            ColorStateList tint = ColorStateList.valueOf(a);
            binding.sliderCardAlpha.setTrackActiveTintList(tint);
            binding.sliderCardAlpha.setThumbTintList(tint);
            binding.sliderCardAlpha.setHaloTintList(
                    ColorStateList.valueOf((a & 0x00FFFFFF) | 0x33000000));
        }
    }

    private void refreshChips() {
        TextView[][] groups = {
                {binding.chipAccent0, binding.chipAccent1, binding.chipAccent2, binding.chipAccent3}};
        int[] picked = {Palette.accentIndex(this)};
        for (int g = 0; g < groups.length; g++) {
            for (int i = 0; i < groups[g].length; i++) {
                boolean on = i == picked[g];
                TextView chip = groups[g][i];
                chip.setBackgroundResource(on
                        ? R.drawable.bg_chip_selected : R.drawable.bg_chip);
                chip.setTextColor(on ? Palette.accentDeep(this) : Palette.SUB);
                chip.setTypeface(null, on ? android.graphics.Typeface.BOLD
                        : android.graphics.Typeface.NORMAL);
            }
        }
    }

    private void showTab(int index) {
        boolean settings = index == 1;
        binding.homeContainer.setVisibility(settings ? View.GONE : View.VISIBLE);
        binding.settingsScroll.setVisibility(settings ? View.VISIBLE : View.GONE);
        if (settings) binding.tvAbout.setText(buildAboutText());
        View page = settings ? binding.settingsScroll : binding.homeContainer;
        page.setAlpha(0f);
        page.setTranslationY(10 * getResources().getDisplayMetrics().density);
        page.animate().alpha(1f).translationY(0f).setDuration(220)
                .setInterpolator(new android.view.animation.DecelerateInterpolator())
                .start();
    }

    private String buildAboutText() {
        String version = "1.11";
        try {
            version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception ignored) { }
        String kernel = System.getProperty("os.version", "?");
        String mgr = suManagerPkg == null ? "未选择" : suManagerPkg;
        String state = new File("/dev/df").exists() ? "已提权" : "未提权";
        return "版本 " + version + "   内核 " + kernel + "\n"
                + "管理器 " + mgr + "   状态 " + state + "\n"
                + "Material 3 Expressive 玻璃界面 · 布局与配色可随时在设置里改";
    }

    /** Fills the two spec sheets under the hero (HomeMaterial.kt InfoCard). */
    private void refreshInfoCard() {
        if (binding == null) return;
        boolean rooted = new File("/dev/df").exists();
        setInfo(binding.tvInfoManager, suManagerPkg == null ? "未选择" : suManagerPkg);
        setInfo(binding.tvInfoKernel, System.getProperty("os.version", "?"));
        setInfo(binding.tvInfoDevice, (Build.MANUFACTURER + " " + Build.MODEL).trim());
        String[] abis = Build.SUPPORTED_ABIS;
        setInfo(binding.tvInfoAbi, abis != null && abis.length > 0 ? abis[0] : "?");
        setInfo(binding.tvInfoSelinux, selinuxState());
        setInfo(binding.tvInfoSeccomp, seccompState());
        setInfo(binding.tvInfoUid, Process.myUid() + (rooted ? " · root" : ""));
    }

    private static void setInfo(TextView v, String text) {
        if (v != null) v.setText(text);
    }

    /** SELinux mode read straight from sysfs - isSELinuxEnforced() is hidden API. */
    private String selinuxState() {
        try (java.io.BufferedReader r = new java.io.BufferedReader(
                new java.io.FileReader("/sys/fs/selinux/enforce"))) {
            String line = r.readLine();
            if (line == null) return "未知";
            return "1".equals(line.trim()) ? "Enforcing" : "Permissive";
        } catch (Exception e) {
            return new File("/sys/fs/selinux").exists() ? "未知" : "Disabled";
        }
    }

    /** Seccomp mode for our own process, straight out of /proc/self/status. */
    private String seccompState() {
        try (java.io.BufferedReader r = new java.io.BufferedReader(
                new java.io.FileReader("/proc/self/status"))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (!line.startsWith("Seccomp:")) continue;
                String v = line.substring(8).trim();
                if ("0".equals(v)) return "已关闭";
                if ("1".equals(v)) return "Strict";
                if ("2".equals(v)) return "Filter";
                return v;
            }
        } catch (Exception ignored) { }
        return "不支持";
    }

    /** Card status line + action label, driven by the same sources of truth as
     *  the Run pill: /dev/df, the failed-run lock and the manager selection. */
    private void renderSuCard() {
        if (binding == null) return;
        boolean rooted = new File("/dev/df").exists();
        String state;
        int dot;
        if (running) {
            state = "提权中 · 正在写入内核";
            dot = Palette.WARN;
        } else if (rooted) {
            state = "已提权 · 工作中";
            dot = Palette.OK;
        } else if (failedRun) {
            state = "上次失败 · 请重启后重试";
            dot = Palette.DANGER;
        } else if (suManagerPkg == null) {
            state = "未选择 · 必需";
            dot = Palette.FAINT;
        } else {
            state = "已就绪 · 可以提权";
            dot = Palette.accent(this);
        }
        binding.suStateText.setText(state);
        android.graphics.drawable.Drawable bg = binding.suStateDot.getBackground();
        if (bg != null) bg.setTint(dot);

        String label;
        boolean enabled = true;
        if (running) {
            label = "提权中…";
            enabled = false;
        } else if (rooted) {
            label = "打开管理器";
        } else if (failedRun) {
            label = "重启后再试";
            enabled = false;
        } else if (suManagerPkg == null) {
            label = "先安装 · 选择管理器";
        } else if (runArmed) {
            label = "再点一次确认";
        } else {
            label = "触发漏洞提权";
        }
        renderStatusPill();
        refreshInfoCard();
    }

    /**
     * SukiSU home-page status area: a pill with a state dot, the state label, a
     * hairline divider and a monospace meta line, plus the zako sticker. Mirrors
     * the "未安装 / 工作中" wording SukiSU uses for the same states.
     */
    /** versionName from the manifest; BuildConfig is not generated for this module. */
    private String appVersion() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "1.11";
        }
    }

    /**
     * Home status card, following SukiSU Nova's two states: InactiveStatusCard draws the dashed
     * "未安装" panel, ActiveStatusCard the filled "工作中" panel with its concentric rings
     * (HomeMaterial.kt:296-491). The pill underneath uses HomeStatusStyle geometry.
     */
    private void renderStatusPill() {
        if (binding == null || binding.statusPill == null) return;
        boolean rooted = new File("/dev/df").exists();
        boolean working = rooted || running;
        String title;
        String label;
        String meta;
        String hint;
        int dot;
        if (running) {
            title = "提权中";
            label = "提权中";
            meta = "写入内核…";
            hint = "正在加载内核模块，请勿退出";
            dot = Palette.accent(this);
        } else if (rooted) {
            title = "工作中";
            label = "工作中";
            meta = "版本：" + appVersion();
            hint = "内核模块已加载，SU 提权可用";
            dot = Palette.accent(this);
        } else if (failedRun) {
            title = "未安装";
            label = "未安装";
            meta = "重试";
            hint = "上次提权失败，重启手机后再试";
            dot = Palette.DANGER;
        } else {
            title = "未安装";
            label = "未安装";
            meta = suManagerPkg == null ? "点击安装" : "点击开始";
            hint = "点击安装";
            dot = suManagerPkg == null ? Palette.FAINT : Palette.accent(this);
        }
        binding.statusLabel.setText(label);
        binding.statusMeta.setText(meta);
        if (binding.statusHint != null) binding.statusHint.setText(hint);
        if (binding.cardStatus != null) {
            binding.cardStatus.setWorking(working);
            binding.cardStatus.setTint(working ? Palette.accent(this) : Palette.SUB);
        }
        if (binding.statusHeroTitle != null) binding.statusHeroTitle.setText(title);
        if (binding.statusVersion != null) {
            binding.statusVersion.setText(working
                    ? "SU " + appVersion() + " \u00b7 内核 " + System.getProperty("os.version", "?")
                    : "");
        }
        // InactiveStatusCard draws Icon + hint at the top; ActiveStatusCard draws
        // mode tags instead. SukiSU never shows both, so neither do we.
        boolean inactive = !working;
        if (binding.statusPill != null) {
            binding.statusPill.setVisibility(working ? View.VISIBLE : View.GONE);
        }
        if (binding.statusHintRow != null) {
            binding.statusHintRow.setVisibility(inactive ? View.VISIBLE : View.GONE);
        }
        // ActiveStatusCard has no button at all: once SU is live the card is read-only.
        if (binding.statusActions != null) {
            binding.statusActions.setVisibility((inactive && !running) ? View.VISIBLE : View.GONE);
        }
        if (binding.statusHintIcon != null) {
            binding.statusHintIcon.setImageResource(
                    failedRun ? R.drawable.ic_m3_bug_report : R.drawable.ic_m3_warning);
            binding.statusHintIcon.setImageTintList(android.content.res.ColorStateList.valueOf(
                    (failedRun || suManagerPkg == null) ? Palette.DANGER : Palette.SUB));
        }
        // SukiSU only offers 越狱 when SELinux is permissive; we have no jailbreak
        // action, so the button stays hidden rather than sitting there dead.
        if (binding.btnJailbreak != null) binding.btnJailbreak.setVisibility(View.GONE);
        android.graphics.drawable.Drawable bg = binding.statusDot.getBackground();
        if (bg != null) bg.setTint(dot);
    }

    /** Re-read the SU manager selection when returning to the app: the user may
     *  have installed or uninstalled a manager while we were in the background,
     *  and the Run button has to reflect that immediately. */
    @Override
    protected void onResume() {
        super.onResume();
        loadSuManagerPref();
        updateRunButton();
        refreshInfoCard();
        // 从设置页返回后，清理旧分身
        if (ExternalCache.hasPermission(this)) {
            mExec.execute(ExternalCache::cleanupClones);
        }
    }

    private void setRootedState() {
        setRootedState(true);
    }

    /** Applies the Modules card. Since 3.2 this is a preference write, not a
     *  root operation: bootstrap.c reads disable_modules and touches a
     *  `disable` flag file in every installed module before it starts ksud
     *  (a broken module otherwise bootloops the device). OFF = modules stay
     *  disabled on the next root, ON = modules load. No su required. */
    private void applyModuleState(boolean on) {
        SharedPreferences sp = mDeCtx.getSharedPreferences("dfroot", MODE_PRIVATE);
        SharedPreferences.Editor ed = sp.edit();
        if (on) ed.remove("disable_modules");
        else ed.putBoolean("disable_modules", true);
        ed.apply();
        binding.modulesSubtitle.setText(on
                ? "已启用 · 下次提权生效"
                : "已禁用 · 提权时不加载模块");
        Toast.makeText(this,
                on ? "已启用模块 · 下次提权生效"
                        : "已禁用模块 · 下次提权生效",
                Toast.LENGTH_SHORT).show();
    }

    // ---- Vr disarm (W1c) ----------------------------------------------------

    /** Vr card: keep the prefs flag in step with the switch and reveal the
     *  auto-row / manual offset field only while the stage is on. The abort
     *  semantics live in the ko: an unresolvable offset renames the bootstrap
     *  away instead of blind-writing the tracepoint. animate=false on load. */
    private void applyVrState(boolean on, boolean animate) {
        SharedPreferences sp = mDeCtx.getSharedPreferences("dfroot", MODE_PRIVATE);
        sp.edit().putBoolean("vr_disarm", on).apply();
        binding.vrSubtitle.setText(on
                ? "开启 - 拉起管理器前拆除 vivo 探针"
                : "关闭 - 不动 sys_exit 探针");
        binding.vrAutoRow.setVisibility(on ? View.VISIBLE : View.GONE);
        if (animate) {
            binding.vrOffsetInput.animate().cancel();
            if (on) {
                binding.vrOffsetInput.setAlpha(0f);
                binding.vrOffsetInput.setVisibility(View.VISIBLE);
                binding.vrOffsetInput.animate().alpha(1f).setDuration(150).start();
            } else {
                binding.vrOffsetInput.animate().alpha(0f).setDuration(120)
                        .withEndAction(() -> binding.vrOffsetInput.setVisibility(View.GONE))
                        .start();
            }
        } else {
            binding.vrOffsetInput.setVisibility(on ? View.VISIBLE : View.GONE);
            binding.vrOffsetInput.setAlpha(1f);
        }
        applyVrAuto(sp.getBoolean("vr_auto", true));
    }

    /** Auto-resolve switch: on = the ko derives the offset from the kernel's
     *  own BTF at runtime, so the manual field is locked (greyed). Off = the
     *  typed offset is passed through unchanged. */
    private void applyVrAuto(boolean on) {
        SharedPreferences sp = mDeCtx.getSharedPreferences("dfroot", MODE_PRIVATE);
        sp.edit().putBoolean("vr_auto", on).apply();
        binding.vrOffsetInput.setEnabled(!on && expertMode);
        binding.vrOffsetInput.animate().alpha(on ? 0.35f : 1f).setDuration(120).start();
        if (on) binding.vrOffsetInput.setTextColor(Palette.INK);
    }

    /** Parses "72" / "0x48" / "0X48" (> 0, < 2^31) and persists the raw text.
     *  Invalid input turns the text red and keeps the last valid value - the
     *  failure never reaches the native runner, which would throw instead. */
    private void saveVrOffset(String text) {
        String t = text.trim();
        boolean valid;
        try {
            boolean hex = t.startsWith("0x") || t.startsWith("0X");
            long v = Long.parseLong(hex ? t.substring(2) : t, hex ? 16 : 10);
            valid = v > 0 && v < (1L << 31);
        } catch (Exception e) {
            valid = false;
        }
        binding.vrOffsetInput.setTextColor(valid ? Palette.INK : Palette.DANGER);
        if (valid) {
            mDeCtx.getSharedPreferences("dfroot", MODE_PRIVATE)
                    .edit().putString("vr_off", t).apply();
        }
    }

    /** Reads files/vr_offset.txt (written by the ko's W1c auto-resolve) and,
     *  when numeric, stores it as the manual offset so the field shows the
     *  value this kernel actually uses (vivo: 72 / 0x48, mainline: 64 / 0x40). */
    private void syncVrOffsetFromKo(SharedPreferences sp) {
        try {
            File vf = new File(createDeviceProtectedStorageContext().getFilesDir(),
                    "vr_offset.txt");
            if (!vf.exists()) return;
            String c = new String(java.nio.file.Files.readAllBytes(vf.toPath()),
                    java.nio.charset.StandardCharsets.UTF_8).trim();
            long v = Long.parseLong(c);
            if (v <= 0 || v > 0x1000) return;
            String nv = String.valueOf(v);
            if (!nv.equals(sp.getString("vr_off", "").trim())) {
                sp.edit().putString("vr_off", nv).apply();
                vrRefresh = true;
                binding.vrOffsetInput.setText(nv);
                vrRefresh = false;
            }
            Log.i(TAG, "vr offset resolved by ko: " + nv);
        } catch (Exception e) {
            Log.i(TAG, "vr offset readback skipped: " + e);
        }
    }

    // ---- SU manager picker --------------------------------------------------

    /** One candidate: an app that actually ships libksud.so. */
    private static final class SuManagerEntry {
        final String packageName;
        final CharSequence label;

        SuManagerEntry(String pkg, CharSequence label) {
            this.packageName = pkg;
            this.label = label;
        }
    }

    /** Every installed app carrying libksud.so in its native lib dir - exactly
     *  the set ExploitRunner.stageAssets() can use, so anything listed here is
     *  guaranteed to pass the runtime check too. */
    private List<SuManagerEntry> scanSuManagers() {
        List<SuManagerEntry> out = new ArrayList<>();
        PackageManager pm = getPackageManager();
        for (ApplicationInfo ai : pm.getInstalledApplications(0)) {
            if (ai.packageName.equals(getPackageName())) continue;
            if (ai.nativeLibraryDir == null) continue;
            if (!new File(ai.nativeLibraryDir, "libksud.so").exists()) continue;
            out.add(new SuManagerEntry(ai.packageName, pm.getApplicationLabel(ai)));
        }
        out.sort((a, b) -> a.label.toString().compareToIgnoreCase(b.label.toString()));
        return out;
    }

    /** Restores the saved selection, dropping it if that app is gone or no
     *  longer ships libksud.so. */
    private void loadSuManagerPref() {
        SharedPreferences sp = mDeCtx.getSharedPreferences("dfroot", MODE_PRIVATE);
        String saved = sp.getString("su_manager", null);
        suManagerPkg = null;
        suManagerLabel = null;
        if (saved != null) {
            for (SuManagerEntry e : scanSuManagers()) {
                if (e.packageName.equals(saved)) {
                    suManagerPkg = e.packageName;
                    suManagerLabel = e.label;
                    break;
                }
            }
            if (suManagerPkg == null) sp.edit().remove("su_manager").apply();
        }
        binding.suManagerSubtitle.setText(suManagerPkg == null
                ? "Not selected - required"
                : suManagerLabel + "  (" + suManagerPkg + ")");
        binding.suManagerSubtitle.setTextColor(suManagerPkg == null
                ? Palette.DANGER : Palette.SUB);
    }

    /** Manager picker, rebuilt after LSPrivilege's LSPrivilegeManagerPickerSheet:
     *  a sheet with a title, an "auto" row first, then one row per candidate
     *  carrying a 40dp app icon, the label, the package, and a check when
     *  selected. The old card-anchored popup is gone. */
    private void showSuManagerPopup() {
        if (binding == null || binding.managerList == null) return;
        final List<SuManagerEntry> apps = scanSuManagers();
        binding.managerList.removeAllViews();
        binding.managerList.addView(managerRow(null, "自动（推荐）", "按顺序尝试已安装的管理器",
                suManagerPkg == null, null));
        if (apps.isEmpty()) {
            TextView none = new TextView(this);
            none.setText("未找到应用");
            none.setGravity(android.view.Gravity.CENTER);
            none.setPadding(0, dp(26), 0, dp(26));
            none.setTextColor(Palette.SUB);
            none.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 15);
            binding.managerList.addView(none);
        }
        for (SuManagerEntry e : apps) {
            binding.managerList.addView(managerRow(e, e.label.toString(), e.packageName,
                    e.packageName.equals(suManagerPkg), e.packageName));
        }
        binding.managerSheet.setVisibility(View.VISIBLE);
        final View panel = binding.managerSheet.getChildAt(1);
        binding.managerSheetScrim.setAlpha(0f);
        binding.managerSheetScrim.animate().alpha(1f).setDuration(160).start();
        panel.post(() -> {
            panel.setTranslationY(panel.getHeight());
            panel.animate().translationY(0f).setDuration(240)
                    .setInterpolator(new android.view.animation.DecelerateInterpolator())
                    .start();
        });
    }

    private void closeManagerSheet() {
        if (binding == null || binding.managerSheet == null) return;
        final View panel = binding.managerSheet.getChildAt(1);
        binding.managerSheetScrim.animate().alpha(0f).setDuration(140).start();
        panel.animate().translationY(panel.getHeight()).setDuration(180)
                .withEndAction(() -> binding.managerSheet.setVisibility(View.GONE)).start();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    /** One selectable row of the picker. Mirrors ManagerPickerRow's geometry:
     *  h24/v12 padding, 40dp icon, 12dp gap, title over a footnote, check on the right. */
    private View managerRow(SuManagerEntry entry, String title, String subtitle,
                            boolean selected, String pkg) {
        android.widget.LinearLayout row = new android.widget.LinearLayout(this);
        row.setOrientation(android.widget.LinearLayout.HORIZONTAL);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        row.setPadding(dp(24), dp(12), dp(24), dp(12));
        row.setBackgroundResource(R.drawable.menu_row_highlight);

        if (pkg != null) {
            android.widget.ImageView icon = new android.widget.ImageView(this);
            try {
                icon.setImageDrawable(getPackageManager().getApplicationIcon(pkg));
            } catch (Exception ignored) { }
            row.addView(icon, new android.widget.LinearLayout.LayoutParams(dp(40), dp(40)));
            android.view.View gap = new android.view.View(this);
            row.addView(gap, new android.widget.LinearLayout.LayoutParams(dp(12), 1));
        }

        android.widget.LinearLayout text = new android.widget.LinearLayout(this);
        text.setOrientation(android.widget.LinearLayout.VERTICAL);
        TextView t = new TextView(this);
        t.setText(title);
        t.setTextColor(Palette.INK);
        t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 16);
        text.addView(t);
        TextView sub = new TextView(this);
        sub.setText(subtitle);
        sub.setTextColor(Palette.SUB);
        sub.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12);
        text.addView(sub);
        row.addView(text, new android.widget.LinearLayout.LayoutParams(
                0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (selected) {
            android.widget.ImageView check = new android.widget.ImageView(this);
            check.setImageResource(R.drawable.ic_m3_check_circle);
            android.widget.LinearLayout.LayoutParams lp =
                    new android.widget.LinearLayout.LayoutParams(dp(20), dp(20));
            lp.setMarginStart(dp(8));
            row.addView(check, lp);
        }

        row.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            selectSuManager(entry);
            closeManagerSheet();
        });
        return row;
    }

    /** Writes the DE pref that bootstrap.c reads as su_manager, then unlocks Run. */
    private void selectSuManager(SuManagerEntry e) {
        android.content.SharedPreferences.Editor ed = mDeCtx
                .getSharedPreferences("dfroot", MODE_PRIVATE).edit();
        if (e == null) {
            // "auto" clears the pin so the scanners pick on every launch.
            ed.remove("su_manager").apply();
            suManagerPkg = null;
            suManagerLabel = null;
            binding.suManagerSubtitle.setText("自动（推荐）");
            binding.suManagerSubtitle.setTextColor(Palette.SUB);
            updateRunButton();
            return;
        }
        ed.putString("su_manager", e.packageName).apply();
        suManagerPkg = e.packageName;
        suManagerLabel = e.label;
        binding.suManagerSubtitle.setText(e.label + "  (" + e.packageName + ")");
        binding.suManagerSubtitle.setTextColor(Palette.SUB);
        updateRunButton();
    }

    /** Run needs a manager selected, no failed-run lock and no existing root. */
    private boolean canRun() {
        return suManagerPkg != null && !failedRun && !new File("/dev/df").exists();
    }

    /** Single place that decides the Run pill's look and enabled state. */
    private void updateRunButton() {
        renderSuCard();
        if (running) return;
        // LicenseGate guard in updateRunButton
        if (!LicenseGate.isGranted()) {
            binding.btnRun.setEnabled(false);
            binding.btnRun.setText("需要卡密");
            binding.btnRun.setTextColor(Palette.SUB);
            binding.btnRun.setBackgroundTintList(ColorStateList.valueOf(Palette.TRACK_OFF));
            ((com.google.android.material.button.MaterialButton) binding.btnRun)
                    .setStrokeColor(ColorStateList.valueOf(Palette.TRACK_OFF));
            return;
        }
        if (new File("/dev/df").exists()) {
            setRootedState(true);
            return;
        }
        if (failedRun) {
            setFailedState();
            return;
        }
        boolean ok = suManagerPkg != null;
        binding.btnRun.setEnabled(ok);
        binding.btnRun.setText("安装");
        binding.btnRun.setTextColor(ok ? Palette.WHITE : Palette.SUB);
        binding.btnRun.setBackgroundTintList(ColorStateList.valueOf(ok ? Palette.accentDeep(this) : Palette.TRACK_OFF));
        ((com.google.android.material.button.MaterialButton) binding.btnRun)
                .setStrokeColor(ColorStateList.valueOf(ok ? Palette.lighten(Palette.accentDeep(this), 0.35f) : Palette.TRACK_OFF));
    }

    /** Failure presentation: left bar label "失败", right label "需重启",
     *  bars + labels red, run pill greyed out like the Running/Rooted state.
     *  The pill stays disabled because the vendor patch is page-cache only:
     *  retrying without rebooting would fail the same way. */
    private void setFailedState() {
        failedRun = true;
        binding.twoStep.setFailed(true);
        binding.twoStep.setSeg1(seg1, "失败");
        binding.twoStep.setSeg2(1f, "需重启", Palette.DANGER);
        binding.btnRun.setEnabled(false);
        binding.btnRun.setText("安装");
        binding.btnRun.setTextColor(Palette.SUB);
        binding.btnRun.setBackgroundTintList(ColorStateList.valueOf(Palette.TRACK_OFF));
        ((com.google.android.material.button.MaterialButton) binding.btnRun)
                .setStrokeColor(ColorStateList.valueOf(Palette.TRACK_OFF));
        renderSuCard();
    }

    private void setRootedState(boolean rooted) {
        runArmed = false;
        // Not rooted does not mean runnable: the manager still has to be picked
        // and a failed run locks the pill until reboot.
        boolean ok = !rooted && canRun();
        int fg = (rooted || !ok) ? Palette.SUB : Palette.WHITE;
        int bg = (rooted || !ok) ? Palette.TRACK_OFF : Palette.accentDeep(this);
        int stroke = (rooted || !ok) ? Palette.TRACK_OFF : Palette.lighten(Palette.accentDeep(this), 0.35f);
        binding.btnRun.setEnabled(ok);
        binding.btnRun.setText(rooted ? "已提权" : "触发漏洞提权");
        binding.btnRun.setTextColor(fg);
        binding.btnRun.setBackgroundTintList(ColorStateList.valueOf(bg));
        ((com.google.android.material.button.MaterialButton) binding.btnRun)
                .setStrokeColor(ColorStateList.valueOf(stroke));
        // Rooted/running: shrink the pill left and pop the KSU circle next to
        // it (lit when rooted); fresh run state: full-width pill, no circle.
        renderSuCard();
    }



    /** Opens the SU manager that is actually selected - pre-3.2 this walked a
     *  hardcoded package list that no longer matches reality. */
    private void openKsu() {
        if (suManagerPkg == null) {
            Toast.makeText(this, "No SU manager selected", Toast.LENGTH_SHORT).show();
            return;
        }
        Intent launch = getPackageManager().getLaunchIntentForPackage(suManagerPkg);
        if (launch == null) {
            Toast.makeText(this, suManagerPkg + " cannot be launched",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(launch);
    }

    private static int mixColor(int a, int b, float t) {
        int ar = (a >> 16) & 0xFF, ag = (a >> 8) & 0xFF, ab = a & 0xFF;
        int br = (b >> 16) & 0xFF, bg = (b >> 8) & 0xFF, bb = b & 0xFF;
        return 0xFF000000
                | (Math.round(ar + (br - ar) * t) << 16)
                | (Math.round(ag + (bg - ag) * t) << 8)
                | Math.round(ab + (bb - ab) * t);
    }

    /** Saves the current log to Downloads and opens the Downloads screen. */
    private void shareLog() {
        String log = logBuffer.length() > 0 ? logBuffer.toString() : readLastLog();
        if (log.trim().isEmpty()) {
            return;
        }
        try {
            ContentValues values = new ContentValues();
            values.put(MediaStore.Downloads.DISPLAY_NAME, "coresu_log.txt");
            values.put(MediaStore.Downloads.MIME_TYPE, "text/plain");
            Uri uri = getContentResolver().insert(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (uri != null) {
                try (java.io.OutputStream out = getContentResolver().openOutputStream(uri)) {
                    out.write(log.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "save log failed", e);
        }
        try {
            startActivity(new Intent(android.app.DownloadManager.ACTION_VIEW_DOWNLOADS));
        } catch (Exception e) {
            Log.e(TAG, "open downloads failed", e);
        }
    }

    private void runExploit() {
        // bootstrap.c reads soft_reboot straight out of the DE prefs, so mirror
        // the Autorun card's choice into the key it reads right before launch.
        SharedPreferences sp = mDeCtx.getSharedPreferences("dfroot", MODE_PRIVATE);
        boolean autoSoftReboot = sp.getBoolean("auto_soft_reboot", false);
        sp.edit().putBoolean("soft_reboot", autoSoftReboot).apply();
        lastFailReason = null;
        try {
            int rc = ExploitRunner.run(mDeCtx, this);
            if (rc != 0) {
                // 0 ok, 1 ksud/bootstrap error, 2 poll timeout or bad setup,
                // 3 failed to patch files (see exp.c markers[]).
                String why = lastFailReason != null ? zhFailReason(lastFailReason)
                        : rc == 1 ? "ksud nonzero exit"
                        : rc == 2 ? "check logcat & dmesg"
                        : rc == 4 ? "vr 探针拆除失败，提权链已中止"
                        : "failed to patch files";
                report("\n=== exploit failed: " + why + " ===\n");
            }
            // Vr auto-resolve readback: the ko's UMH shell writes the resolved
            // funcs offset (or "fail") into the DE files dir. A numeric value is
            // this kernel's ground truth, so it corrects the stored manual value.
            // "fail" means the chain already aborted - nothing to learn from it.
            if (rc == 0 && sp.getBoolean("vr_disarm", false)
                    && sp.getBoolean("vr_auto", true)) {
                syncVrOffsetFromKo(sp);
            }
            mDeCtx.getSharedPreferences("dfroot", MODE_PRIVATE)
                    .edit().putBoolean("last_run_success", rc == 0).apply();
        } catch (Exception e) {
            Log.e(TAG, "exploit exception", e);
            report("\nexception: " + e + "\n");
        } finally {
            mMain.post(() -> {
                running = false;
                boolean rooted = new File("/dev/df").exists();
                if (rooted) {
                    setRootedState(true);
                    binding.twoStep.setSeg2(1f, "完成", Palette.INK);
                } else {
                    setFailedState();
                    setRootedState(false);
                }
                updateLogVisibility();
                syncLogCloseEnabled();
                syncLogCloseEnabled();
            });
        }
    }

    private void openUrl(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Exception e) {
            Toast.makeText(this, "No browser found", Toast.LENGTH_SHORT).show();
        }
    }

}
