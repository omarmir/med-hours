package com.medhours.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.app.Dialog;
import android.app.TimePickerDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.format.DateFormat;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import com.medhours.app.ScreenUi.Icon;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static com.medhours.app.ScreenUi.MATCH;
import static com.medhours.app.ScreenUi.WRAP;
import static com.medhours.app.ScreenUi.Style.FILLED;
import static com.medhours.app.ScreenUi.Style.OUTLINED;
import static com.medhours.app.ScreenUi.Style.TEXT;
import static com.medhours.app.ScreenUi.Style.TONAL;

public final class MainActivity extends Activity {
    private enum Screen { TODAY, MONTH, BACKUP, PRIVACY }
    private static final String[] TABS = {"Today", "Month", "Backup"};
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final int[] scrollPositions = new int[Screen.values().length];
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            refreshElapsed();
            handler.postDelayed(this, 30_000);
        }
    };
    private ScreenUi ui;
    private Store store;
    private Backup backup;
    private Screen screen = Screen.TODAY;
    private LocalDate selectedDate = LocalDate.now();
    private YearMonth selectedMonth = YearMonth.now();
    private FrameLayout root;
    private TextView snackbar;
    private final Runnable dismissSnackbar = () -> {
        if (snackbar != null) {
            root.removeView(snackbar);
            snackbar = null;
        }
    };
    private LinearLayout layout;
    private ScrollView scroll;
    private TextView timerElapsed;
    private Time.Timer visibleTimer;
    private String notifiedBackupError;
    private String startupError;
    private EditorSession editor;
    private String stopType;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        ui = new ScreenUi(this);
        if (state != null) {
            screen = Screen.valueOf(state.getString("screen", "TODAY"));
            selectedDate = LocalDate.parse(state.getString("date", LocalDate.now().toString()));
            selectedMonth = YearMonth.parse(state.getString("month", YearMonth.now().toString()));
            int[] savedScroll = state.getIntArray("scroll");
            if (savedScroll != null) System.arraycopy(savedScroll, 0, scrollPositions, 0, scrollPositions.length);
        } else {
            Screen destination = destination(getIntent());
            if (destination != null) screen = destination;
        }
        root = new FrameLayout(this) {
            @Override protected void onDraw(android.graphics.Canvas canvas) {
                super.onDraw(canvas);
                canvas.save();
                canvas.clipRect(0, 0, getWidth(), getHeight() - getPaddingBottom());
                canvas.drawColor(ui.background);
                canvas.restore();
            }
        };
        root.setBackgroundColor(ui.navigation);
        layout = ui.column(0);
        root.addView(layout, new FrameLayout.LayoutParams(MATCH, MATCH));
        setContentView(root);
        configureSystemBars();
        try {
            store = new Store(this);
            backup = new Backup(this, store, this::backupChanged);
        } catch (RuntimeException failure) {
            startupError = message(failure);
        }
        render(false);
        if (backup != null) backup.initialize();
        if (state != null && store != null) {
            Bundle edit = state.getBundle("editor");
            if (edit != null) {
                Time.Block block = store.blocks().stream()
                    .filter(item -> item.id == edit.getLong("id"))
                    .findFirst().orElse(null);
                if (edit.getLong("id") == 0 || block != null) {
                    new EditorSession(block, LocalDate.parse(edit.getString("date")),
                        LocalTime.parse(edit.getString("start")), LocalTime.parse(edit.getString("end")),
                        edit.getString("type")).show();
                }
            } else if (state.getString("stopType") != null && store.timer() != null) {
                stopTimerDialog(state.getString("stopType"));
            }
        }
    }

    @SuppressWarnings("deprecation")
    private void configureSystemBars() {
        Window window = getWindow();
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false);
            window.setStatusBarColor(Color.TRANSPARENT);
            window.setNavigationBarColor(Color.TRANSPARENT);
            android.view.WindowInsetsController controller = window.getDecorView().getWindowInsetsController();
            if (controller != null) {
                int lightBars = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                    | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                controller.setSystemBarsAppearance(ui.dark ? 0 : lightBars, lightBars);
            }
            root.setOnApplyWindowInsetsListener((view, insets) -> {
                Insets padding = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                root.setPadding(padding.left, padding.top, padding.right, padding.bottom);
                return insets;
            });
            root.requestApplyInsets();
        } else {
            window.setStatusBarColor(ui.background);
            window.setNavigationBarColor(ui.navigation);
            int lightBars = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            if (Build.VERSION.SDK_INT >= 26) lightBars |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            window.getDecorView().setSystemUiVisibility(ui.dark ? 0 : lightBars);
        }
    }

    @Override public void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        rememberScroll();
        state.putString("screen", screen.name());
        state.putString("date", selectedDate.toString());
        state.putString("month", selectedMonth.toString());
        state.putIntArray("scroll", scrollPositions);
        if (editor != null) state.putBundle("editor", editor.saveState());
        if (stopType != null) state.putString("stopType", stopType);
    }

    @Override protected void onResume() {
        super.onResume();
        if (screen == Screen.TODAY && store != null) render(true);
        handler.post(tick);
    }

    @Override protected void onPause() {
        handler.removeCallbacks(tick);
        super.onPause();
    }

    @Override protected void onDestroy() {
        handler.removeCallbacks(dismissSnackbar);
        if (backup != null) backup.close();
        else if (store != null) store.close();
        super.onDestroy();
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (backup != null) backup.onActivityResult(request, result, data);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        Screen destination = destination(intent);
        if (destination != null) show(destination);
    }

    private static Screen destination(Intent intent) {
        if (intent == null || !Intent.ACTION_VIEW.equals(intent.getAction())) return null;
        Uri uri = intent.getData();
        if (uri == null || !"medhours".equals(uri.getScheme()) || !uri.isHierarchical()) return null;
        String authority = uri.getEncodedAuthority();
        String path = uri.getEncodedPath();
        if (authority != null && !authority.isEmpty() && path != null && !path.isEmpty() && !"/".equals(path)) {
            return null;
        }
        String route = authority != null && !authority.isEmpty() ? authority : path;
        if (route == null || route.isEmpty() || route.equals("/")) return Screen.TODAY;
        if (route.startsWith("/")) route = route.substring(1);
        if (route.endsWith("/")) route = route.substring(0, route.length() - 1);
        return switch (route) {
            case "today", "index" -> Screen.TODAY;
            case "month" -> Screen.MONTH;
            case "backup" -> Screen.BACKUP;
            case "privacy" -> Screen.PRIVACY;
            default -> null;
        };
    }

    @Override public void onBackPressed() {
        if (screen == Screen.PRIVACY) show(Screen.BACKUP);
        else if (screen != Screen.TODAY) show(Screen.TODAY);
        else super.onBackPressed();
    }

    private void rememberScroll() {
        if (scroll != null) scrollPositions[screen.ordinal()] = scroll.getScrollY();
    }

    private void show(Screen next) {
        if (screen == next) return;
        rememberScroll();
        screen = next;
        render(false);
    }

    private void render(boolean keepScroll) {
        if (keepScroll) rememberScroll();
        int startAt = scrollPositions[screen.ordinal()];
        timerElapsed = null;
        layout.removeAllViews();
        scroll = new RefreshScroll(this::refresh);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        scroll.setVerticalScrollBarEnabled(false);
        layout.addView(scroll, new LinearLayout.LayoutParams(MATCH, 0, 1));
        LinearLayout body = ui.column(16);
        int padding = ui.dp(screen == Screen.PRIVACY ? 20 : 16);
        body.setPadding(padding, padding, padding, ui.dp(screen == Screen.PRIVACY ? 48 : 96));
        body.setClipToPadding(false);
        scroll.addView(body, new ScrollView.LayoutParams(MATCH, WRAP));
        try {
            if (screen == Screen.PRIVACY) {
                privacy(body);
            } else if (startupError != null) {
                ui.add(body, ui.header("Med Hours", null, null));
                ui.add(body, ui.empty("Database failed to open", startupError));
            } else {
                switch (screen) {
                    case TODAY -> today(body);
                    case MONTH -> month(body);
                    case BACKUP -> backup(body);
                    default -> throw new AssertionError(screen);
                }
            }
        } catch (RuntimeException failure) {
            ui.add(body, ui.empty("Time entries failed to load.", message(failure)));
        }
        addNavigation();
        ScrollView current = scroll;
        if (startAt > 0) current.post(() -> current.scrollTo(0, startAt));
    }

    private void addNavigation() {
        LinearLayout nav = ui.column(0);
        nav.setBackgroundColor(ui.navigation);
        View border = ui.divider();
        border.setBackgroundColor(ui.choose(0xfff0f0f3, 0xff212225));
        nav.addView(border);
        LinearLayout tabs = ui.row();
        nav.addView(tabs, new LinearLayout.LayoutParams(MATCH, ui.dp(48)));
        for (int index = 0; index < TABS.length; index++) {
            Screen destination = Screen.values()[index];
            int color = screen == destination ? ui.navActive : ui.navInactive;
            LinearLayout tab = ui.column(0);
            tab.setGravity(Gravity.CENTER);
            tab.setContentDescription(TABS[index]);
            tab.setSelected(screen == destination);
            tab.setFocusable(true);
            tab.setBackground(new RippleDrawable(ColorStateList.valueOf(0x24000000), null, new ColorDrawable(Color.WHITE)));
            View icon = ui.tabIcon(index, color);
            icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            tab.addView(icon, new LinearLayout.LayoutParams(ui.dp(24), ui.dp(26)));
            TextView caption = ui.text(TABS[index], 10, color, true);
            caption.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            tab.addView(caption, new LinearLayout.LayoutParams(WRAP, WRAP));
            tab.setOnClickListener(view -> show(destination));
            tabs.addView(tab, new LinearLayout.LayoutParams(0, MATCH, 1));
        }
        ui.add(layout, nav);
    }

    private void refresh() {
        if (screen == Screen.BACKUP && backup != null && backup.userEmail() != null && !backup.busy()) backup.refresh();
        else render(true);
    }

    private static DateTimeFormatter dateFormat(String skeleton) {
        Locale locale = Locale.getDefault();
        return DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, skeleton), locale);
    }

    private static String readableDate(LocalDate date) { return date.format(dateFormat("EEEMMMd")); }
    private static String readableMonth(YearMonth month) { return month.format(dateFormat("yMMMM")); }

    private void changeDate(LocalDate next) {
        selectedDate = next;
        render(true);
    }

    private void changeMonth(YearMonth next) {
        selectedMonth = next;
        render(true);
    }

    private void today(LinearLayout body) {
        String day = selectedDate.toString();
        String date = readableDate(selectedDate);
        ui.add(body, ui.header("Med Hours", date, ui.compact(ui.button("Today", OUTLINED, () -> changeDate(LocalDate.now())))));
        ui.add(body, ui.rail(date, "day", () -> changeDate(selectedDate.minusDays(1)), () -> changeDate(selectedDate.plusDays(1))));

        visibleTimer = store.timer();
        LinearLayout timer = ui.card(16, ui.panel, 16);
        LinearLayout timerTitle = ui.column(0);
        ui.add(timerTitle, ui.text("Active timer", 16, ui.ink, true));
        String timerStatus = visibleTimer == null ? "No timer is running"
            : visibleTimer.pausedAt == null ? "Started " + Time.clock(visibleTimer.startAt)
            : "Paused " + Time.clock(visibleTimer.pausedAt);
        ui.add(timerTitle, ui.muted(timerStatus, 14));
        ui.add(timer, timerTitle);
        timerElapsed = ui.text("0m", 36);
        ui.add(timer, timerElapsed);
        refreshElapsed();
        if (visibleTimer == null) {
            ui.add(timer, ui.button("Start timer", FILLED, Icon.PLAY, () -> mutate(store::start, false)));
        } else {
            LinearLayout actions = ui.row();
            boolean paused = visibleTimer.pausedAt != null;
            ui.weight(actions, ui.compact(ui.button(paused ? "Resume" : "Pause", TONAL, paused ? Icon.PLAY : Icon.PAUSE,
                () -> mutate(paused ? store::resume : store::pause, false))), 0);
            ui.weight(actions, ui.compact(ui.button("Stop", FILLED, Icon.STOP, () -> stopTimerDialog("direct"))), 8);
            Button cancel = ui.button("Cancel", OUTLINED, Icon.CANCEL, () -> mutate(store::cancel, false));
            ui.buttonColors(cancel, OUTLINED, 0xfffff4f2, 0xff8f1d18);
            cancel.setTextColor(0xff8f1d18);
            ui.weight(actions, ui.compact(cancel), 8);
            ui.add(timer, actions);
        }
        ui.add(body, timer);

        List<Time.Block> entries = new ArrayList<>();
        int direct = 0;
        int indirect = 0;
        for (Time.Block block : store.blocks()) {
            if (!day.equals(block.workDate)) continue;
            entries.add(block);
            if ("direct".equals(block.blockType)) direct += block.durationMinutes;
            else indirect += block.durationMinutes;
        }
        entries.sort(Comparator.comparing(block -> block.startAt));
        LinearLayout totals = ui.row();
        ui.weight(totals, ui.metric("Direct time", Time.duration(direct), false), 0);
        ui.weight(totals, ui.metric("Daily units", String.valueOf(Time.units(direct)), false), 12);
        ui.weight(totals, ui.metric("Indirect", String.valueOf(Time.units(indirect)), false), 12);
        ui.add(body, totals);

        int recommendation = Time.indirectUnits(direct);
        LinearLayout blocksHeader = ui.row();
        LinearLayout heading = ui.column(0);
        ui.add(heading, ui.text("Blocks", 22));
        ui.add(heading, ui.muted("Recommended indirect: " + recommendation + (recommendation == 1 ? " unit" : " units"), 12));
        ui.weight(blocksHeader, heading, 0);
        blocksHeader.addView(ui.button("Add", TONAL, Icon.ADD, () -> openEditor(null)));
        ui.add(body, blocksHeader);
        if (entries.isEmpty()) {
            ui.add(body, ui.empty("No blocks recorded", "Start the timer or add a manual block for this date."));
        } else {
            LinearLayout list = ui.column(10);
            for (Time.Block block : entries) ui.add(list, blockRow(block));
            ui.add(body, list);
        }
    }

    private LinearLayout blockRow(Time.Block block) {
        boolean direct = "direct".equals(block.blockType);
        LinearLayout border = ui.row();
        int accent = direct ? 0xff126c52 : 0xff8a5a00;
        border.setBackground(ui.shape(accent, 8, null));
        border.setPadding(ui.dp(5), 0, 0, 0);
        LinearLayout line = ui.row();
        line.setBackground(ui.shape(ui.paper, 8, ui.border));
        line.setPadding(ui.dp(12), ui.dp(4), ui.dp(12), ui.dp(4));
        line.setMinimumHeight(ui.dp(42));
        border.addView(line, new LinearLayout.LayoutParams(MATCH, WRAP));

        String range = Time.clock(block.startAt) + " - " + Time.clock(block.endAt);
        LinearLayout details = ui.row();
        TextView time = ui.text(range, 11, ui.ink, true);
        time.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        time.setSingleLine();
        time.setEllipsize(android.text.TextUtils.TruncateAt.END);
        TextView duration = ui.muted(Time.duration(block.durationMinutes), 12);
        duration.setSingleLine();
        details.addView(time);
        LinearLayout.LayoutParams durationPosition = new LinearLayout.LayoutParams(ui.dp(46), WRAP);
        durationPosition.setMarginStart(ui.dp(8));
        details.addView(duration, durationPosition);
        ui.weight(line, details, 0);

        TextView type = ui.text(direct ? "D" : "I", 11, direct ? accent : 0xff6f4600, true);
        type.setGravity(Gravity.CENTER);
        type.setContentDescription(direct ? "Direct" : "Indirect");
        type.setBackground(ui.shape(direct ? 0xfff4fbf7 : 0xfffff8e8, 8, accent));
        line.addView(type, new LinearLayout.LayoutParams(ui.dp(30), ui.dp(26)));
        TextView source = ui.text(block.source, 11, ui.ink, true);
        source.setGravity(Gravity.CENTER);
        source.setPadding(ui.dp(10), 0, ui.dp(10), 0);
        LinearLayout.LayoutParams sourcePosition = new LinearLayout.LayoutParams(WRAP, ui.dp(26));
        sourcePosition.setMarginStart(ui.dp(6));
        line.addView(source, sourcePosition);
        LinearLayout.LayoutParams editPosition = new LinearLayout.LayoutParams(ui.dp(30), ui.dp(30));
        editPosition.setMarginStart(ui.dp(6));
        line.addView(ui.symbol(Icon.EDIT, "Edit block " + range, 18, () -> openEditor(block)), editPosition);
        return border;
    }

    private void refreshElapsed() {
        if (timerElapsed != null) {
            timerElapsed.setText(Time.duration(visibleTimer == null ? 0 : Time.elapsed(visibleTimer, Instant.now())));
        }
    }

    private void month(LinearLayout body) {
        String month = readableMonth(selectedMonth);
        ui.add(body, ui.header("Month", month, ui.compact(ui.button("Current", OUTLINED, () -> changeMonth(YearMonth.now())))));
        ui.add(body, ui.rail(month, "month", () -> changeMonth(selectedMonth.minusMonths(1)), () -> changeMonth(selectedMonth.plusMonths(1))));

        Time.Month summary = Time.month(store.blocks(), selectedMonth.toString());
        int directMinutes = summary.directMinutes;
        int directUnits = summary.directUnits;
        int indirectUnits = summary.indirectUnits;
        int cap = Time.indirectUnits(directMinutes);
        int delta = indirectUnits - cap;
        LinearLayout metrics = ui.row();
        ui.weight(metrics, ui.metric("Direct hours", String.format(Locale.ROOT, "%.2f", directMinutes / 60.0), false), 0);
        ui.weight(metrics, ui.metric("Direct units", String.valueOf(directUnits), false), 12);
        ui.weight(metrics, ui.metric("Indirect", String.valueOf(indirectUnits), delta > 0), 12);
        ui.add(body, metrics);

        LinearLayout panel = ui.card(14, ui.panel, 16);
        LinearLayout heading = ui.column(0);
        ui.add(heading, ui.text("Indirect cap", 16, ui.ink, true));
        ui.add(heading, ui.muted("Raw direct minutes x 0.3333, floored to full units.", 14));
        ui.add(panel, heading);
        panel.addView(ui.divider());
        LinearLayout capRows = ui.column(8);
        ui.add(capRows, keyValue("Cap minutes", String.format(Locale.ROOT, "%.1f", Time.cap(directMinutes)), 16));
        ui.add(capRows, keyValue("Recommended indirect units", String.valueOf(cap), 16));
        ui.add(capRows, keyValue("Actual indirect units", String.valueOf(indirectUnits), 16));
        LinearLayout.LayoutParams chipPosition = new LinearLayout.LayoutParams(WRAP, WRAP);
        chipPosition.gravity = Gravity.END;
        TextView capBadge = ui.text(delta > 0 ? delta + " over" : Math.abs(delta) + " under",
            14, delta > 0 ? 0xff4f3100 : 0xff1d2b23, true);
        capBadge.setPadding(ui.dp(10), ui.dp(4), ui.dp(10), ui.dp(4));
        capBadge.setBackground(ui.shape(delta > 0 ? 0xffffe7a3 : 0xffe7eee9, 6,
            delta > 0 ? 0xff7a4b00 : 0xff5f6f66));
        capRows.addView(capBadge, chipPosition);
        ui.add(panel, capRows);
        ui.add(body, panel);
        ui.add(body, ui.text("Daily summaries", 22));
        if (summary.days.isEmpty()) {
            ui.add(body, ui.empty("No time this month", "Monthly totals update as daily blocks are recorded."));
        } else {
            LinearLayout list = ui.column(10);
            for (Map.Entry<String, Time.Day> entry : summary.days.entrySet()) {
                LinearLayout line = ui.row();
                line.setBackground(ui.shape(ui.paper, 8, ui.border));
                ui.pad(line, 16);
                LinearLayout description = ui.column(0);
                ui.add(description, ui.text(readableDate(LocalDate.parse(entry.getKey())), 16, ui.ink, true));
                ui.add(description, ui.muted(entry.getKey(), 14));
                ui.weight(line, description, 0);
                line.addView(dayMetric("Direct", entry.getValue().directMinutes));
                LinearLayout.LayoutParams indirectPosition = new LinearLayout.LayoutParams(WRAP, WRAP);
                indirectPosition.setMarginStart(ui.dp(16));
                line.addView(dayMetric("Indirect", entry.getValue().indirectMinutes), indirectPosition);
                ui.add(list, line);
            }
            ui.add(body, list);
        }
    }

    private LinearLayout dayMetric(String label, int minutes) {
        LinearLayout column = ui.column(0);
        column.setGravity(Gravity.END);
        column.setMinimumWidth(ui.dp(58));
        column.addView(ui.muted(label, 12));
        column.addView(ui.text(Time.units(minutes) + " units", 14, ui.ink, true));
        column.addView(ui.muted(Time.duration(minutes), 12));
        return column;
    }

    private LinearLayout keyValue(String key, String value, int valueSize) {
        LinearLayout line = ui.row();
        ui.weight(line, ui.text(key, 14), 0);
        TextView valueView = ui.text(value, valueSize, ui.ink, true);
        valueView.setGravity(Gravity.END);
        valueView.setMaxWidth(ui.dp(180));
        line.addView(valueView);
        return line;
    }

    private void mutate(Runnable action, boolean queueBackup) {
        try {
            action.run();
            if (queueBackup) backup.queueAutoBackup();
            render(true);
        } catch (RuntimeException failure) {
            showError(message(failure));
        }
    }

    private String message(Throwable failure) {
        String text = failure.getMessage();
        return text == null || text.trim().isEmpty() ? "The action could not be completed." : text;
    }

    private void showError(String message) {
        handler.removeCallbacks(dismissSnackbar);
        dismissSnackbar.run();
        snackbar = ui.text(message, 14, ui.choose(0xfff4eff4, 0xff313033), false);
        snackbar.setBackground(ui.shape(ui.choose(0xff313033, 0xffe6e1e5), 4, null));
        snackbar.setPadding(ui.dp(16), ui.dp(14), ui.dp(16), ui.dp(14));
        snackbar.setElevation(ui.dp(6));
        snackbar.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        snackbar.setOnClickListener(view -> dismissSnackbar.run());
        FrameLayout.LayoutParams position = new FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM);
        position.setMargins(ui.dp(8), 0, ui.dp(8), ui.dp(57));
        root.addView(snackbar, position);
        handler.postDelayed(dismissSnackbar, 7_000);
    }

    private void backupChanged() {
        if (isDestroyed()) return;
        if (screen == Screen.BACKUP || ("restored".equals(backup.status()) && screen != Screen.PRIVACY)) {
            render(true);
        }
        String failure = backup.error();
        if (failure != null && !failure.equals(notifiedBackupError)) showError(failure);
        notifiedBackupError = failure;
    }

    private static String value(org.json.JSONObject object, String key) {
        return object == null || object.isNull(key) ? null : object.optString(key, null);
    }

    private static String dateTime(String iso) {
        return iso == null ? "Never" : Instant.parse(iso).atZone(ZoneId.systemDefault()).format(dateFormat("MMMdjm"));
    }

    private void backup(LinearLayout body) {
        boolean connected = backup.userEmail() != null;
        boolean busy = backup.busy();
        List<Backup.File> files = backup.files();
        org.json.JSONObject state = backup.state();
        String account = value(state, "accountEmail");
        String fileId = value(state, "lastSuccessfulFileId");
        String fingerprint = value(state, "lastSuccessfulFingerprint");
        boolean filePresent = files.stream().anyMatch(file -> file.id.equals(fileId));
        String status = backup.status();
        boolean waiting = status.equals("scheduled") || status.equals("uploading");
        String email = connected ? backup.userEmail().toLowerCase(Locale.ROOT) : null;
        boolean unlinked = connected && !waiting && ((account != null && !account.equals(email))
            || (fingerprint != null && !filePresent) || (fingerprint == null && !files.isEmpty()));
        String lastUploaded = connected && email.equals(account) && filePresent
            ? value(state, "lastSuccessfulAt") : null;
        String error = backup.error();
        if (error == null) error = value(state, "lastError");
        String statusText = !connected ? "Not connected" : error != null ? error : unlinked
            ? (files.isEmpty() ? "Select Backup now" : "Choose restore or Backup now") : status;

        Button signOut = connected ? ui.button("Sign out", OUTLINED, backup::signOut) : null;
        if (signOut != null) signOut.setEnabled(!busy);
        ui.add(body, ui.header("Backup", "Hidden Google Drive app data", signOut));

        LinearLayout connection = ui.row();
        ui.pad(connection, 14);
        connection.setBackground(ui.shape(ui.surface, 8, null));
        connection.setElevation(ui.dp(3));
        FrameLayout iconBox = new FrameLayout(this);
        iconBox.setBackground(ui.shape(ui.good, 8, null));
        iconBox.addView(ui.icon(Icon.CLOUD, ui.titleInk, 30),
            new FrameLayout.LayoutParams(ui.dp(30), ui.dp(30), Gravity.CENTER));
        connection.addView(iconBox, new LinearLayout.LayoutParams(ui.dp(48), ui.dp(48)));
        LinearLayout accountCopy = ui.column(0);
        String name = connected ? backup.userName() : "Connect Google Drive";
        if (name == null || name.isEmpty()) name = "Google Drive connected";
        ui.add(accountCopy, ui.text(name, 16, ui.ink, true));
        ui.add(accountCopy, ui.muted(connected ? backup.userEmail()
            : "Use your Google account to store private app-only snapshots.", 14));
        ui.weight(connection, accountCopy, 12);
        if (!connected) {
            Button connect = ui.button("Connect", FILLED, Icon.GOOGLE, backup::connect);
            connect.setEnabled(!busy);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(WRAP, WRAP);
            params.setMarginStart(ui.dp(12));
            connection.addView(connect, params);
        }
        ui.add(body, connection);

        LinearLayout statusCard = ui.card(14, ui.panel, 16);
        LinearLayout statusHead = ui.row();
        LinearLayout statusCopy = ui.column(0);
        ui.add(statusCopy, ui.text("Backup status", 16, ui.ink, true));
        ui.add(statusCopy, ui.muted("Last uploaded " + dateTime(lastUploaded), 14));
        ui.weight(statusHead, statusCopy, 0);
        if (waiting) {
            ProgressBar indicator = new ProgressBar(this);
            indicator.setContentDescription("Backup " + status);
            statusHead.addView(indicator, new LinearLayout.LayoutParams(ui.dp(22), ui.dp(22)));
        }
        ui.add(statusCard, statusHead);
        statusCard.addView(ui.divider());
        LinearLayout statusRows = ui.column(8);
        ui.add(statusRows, keyValue("Current state", statusText, 14));
        ui.add(statusRows, keyValue("Drive versions", String.valueOf(files.size()), 14));
        ui.add(statusCard, statusRows);
        if (unlinked) {
            ui.add(statusCard, ui.muted("This Drive account is not linked to this device's last successful backup. "
                + "Review existing versions, then select Backup now if you want to save this device here.", 12));
        }
        LinearLayout actions = ui.row();
        Button now = ui.button("Backup now", FILLED, Icon.UPLOAD, backup::backupNow);
        now.setPadding(ui.dp(14), 0, ui.dp(18), 0);
        now.setEnabled(connected && !busy);
        Backup.File latest = files.isEmpty() ? null : files.get(0);
        Button restore = ui.button("Restore latest", OUTLINED, Icon.RESTORE, () -> previewRestore(latest));
        restore.setEnabled(latest != null && !busy);
        restore.setPadding(ui.dp(14), 0, ui.dp(18), 0);
        actions.addView(now);
        LinearLayout.LayoutParams restorePosition = new LinearLayout.LayoutParams(WRAP, WRAP);
        restorePosition.setMarginStart(ui.dp(10));
        actions.addView(restore, restorePosition);
        ui.add(statusCard, actions);
        ui.add(body, statusCard);

        LinearLayout versions = ui.row();
        LinearLayout title = ui.column(0);
        ui.add(title, ui.text("Recent versions", 22));
        ui.add(title, ui.muted("Latest 10 snapshots are kept after each upload.", 12));
        ui.weight(versions, title, 0);
        Button refresh = ui.symbol(Icon.REFRESH, "Refresh backups", 24, backup::refresh);
        refresh.setEnabled(connected && !busy);
        versions.addView(refresh, new LinearLayout.LayoutParams(ui.dp(46), ui.dp(46)));
        ui.add(body, versions);

        if (!connected) {
            ui.add(body, ui.empty("No Drive account connected", "Connect before creating or restoring backup files."));
        } else if (files.isEmpty()) {
            ui.add(body, ui.empty("No backups yet", "Create a backup now or wait for the next saved block change."));
        } else {
            LinearLayout list = ui.column(10);
            for (int index = 0; index < files.size(); index++) {
                Backup.File file = files.get(index);
                LinearLayout row = ui.row();
                row.setBackground(ui.shape(ui.paper, 8, ui.border));
                ui.pad(row, 16);
                LinearLayout copy = ui.column(4);
                ui.add(copy, ui.text(index == 0 ? "Latest backup" : "Backup " + (index + 1), 14, ui.ink, true));
                ui.add(copy, ui.muted(dateTime(file.createdTime == null ? file.modifiedTime : file.createdTime), 12));
                ui.weight(row, copy, 0);
                Button restoreFile = ui.button("Restore", TONAL, Icon.RESTORE, () -> previewRestore(file));
                restoreFile.setEnabled(!busy);
                row.addView(restoreFile);
                ui.add(list, row);
            }
            ui.add(body, list);
        }
        ui.add(body, ui.button("Privacy policy", TEXT, () -> show(Screen.PRIVACY)));
    }

    private void previewRestore(Backup.File file) {
        if (file == null) return;
        backup.preview(file, preview -> {
            if (isFinishing() || isDestroyed()) return;
            int count = preview.blocks.size();
            new AlertDialog.Builder(this)
                .setTitle("Replace local blocks?")
                .setMessage("Backup exported " + dateTime(preview.exportedAt) + " contains " + count
                    + (count == 1 ? " block." : " blocks.") + " Restore will replace saved blocks and clear any active timer.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Restore", (dialog, button) -> backup.restore(preview))
                .show();
        });
    }

    private void privacy(LinearLayout body) {
        LinearLayout header = ui.column(8);
        ui.add(header, ui.button("Back", TEXT, Icon.BACK, () -> show(Screen.BACKUP)));
        ui.add(header, ui.text("Privacy policy", 28));
        ui.add(body, header);
        ui.add(body, ui.text("Effective September 24, 2026", 12));
        ui.add(body, ui.text("Med Hours records work dates, times, block types, and timer status on your device. "
            + "The app has no fields for patient names, patient identifiers, or clinical notes. Work patterns may still be personal information.", 14));
        ui.add(body, ui.text("Optional Google Drive backup", 16, ui.ink, true));
        ui.add(body, ui.text("If you connect Google Drive, the app uses Google Sign-In to access only its hidden Drive app data folder. "
            + "It shows your Google account name and email so you can identify the connected account, and stores the email locally to prevent "
            + "automatic backups to another account. Saved time blocks are uploaded directly from your device to that account and read when you restore. "
            + "Up to ten recent snapshots are kept after a successful upload. Google processes this data under its own terms and privacy policy. "
            + "The developer does not operate a backup server or receive your Google access token or time blocks.", 14));
        ui.add(body, ui.text("Storage and your choices", 16, ui.ink, true));
        ui.add(body, ui.text("The app has no advertising or analytics SDKs and does not sell your data. Without Drive backup, blocks stay in the local "
            + "SQLite database. Drive requests use encrypted HTTPS. Android's separate automatic app data backup is disabled. You can edit or delete blocks "
            + "in the app. Uninstalling removes local data. Signing out stops new uploads, although one already in progress may finish. Sign-out leaves "
            + "existing Drive snapshots; you can delete hidden app data through Google Drive connected-app settings. Google may retain data under its own policies.", 14));
        ui.add(body, ui.text("Contact", 16, ui.ink, true));
        ui.add(body, ui.text("For privacy questions or deletion help, email omarshirazmir@gmail.com. If data practices change, "
            + "this policy will be updated before the change is released.", 14));
        ui.add(body, ui.button("Email privacy contact", TEXT, () -> {
            try {
                startActivity(new Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:omarshirazmir@gmail.com")));
            } catch (ActivityNotFoundException missing) {
                showError("No email app is available.");
            }
        }));
    }

    private void openEditor(Time.Block block) {
        LocalDate date = block == null ? selectedDate : LocalDate.parse(block.workDate);
        LocalTime start = block == null ? LocalTime.now().withMinute(0).withSecond(0).withNano(0)
            : Instant.parse(block.startAt).atZone(ZoneId.systemDefault()).toLocalTime();
        LocalTime end = block == null ? start.plusHours(1)
            : Instant.parse(block.endAt).atZone(ZoneId.systemDefault()).toLocalTime();
        new EditorSession(block, date, start, end, block == null ? "direct" : block.blockType).show();
    }

    private Dialog sheet(LinearLayout content) {
        Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        ScrollView wrapper = new ScrollView(this);
        wrapper.setVerticalScrollBarEnabled(false);
        wrapper.addView(content, new ScrollView.LayoutParams(MATCH, WRAP));
        content.setElevation(ui.dp(4));
        dialog.setContentView(wrapper);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.setGravity(Gravity.CENTER);
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            WindowManager.LayoutParams params = window.getAttributes();
            params.dimAmount = 0.34f;
            params.y = 0;
            window.setAttributes(params);
        }
        dialog.show();
        if (window != null) {
            window.setLayout(getResources().getDisplayMetrics().widthPixels - ui.dp(32), WRAP);
            if (Build.VERSION.SDK_INT >= 30) {
                android.view.WindowInsetsController controller = window.getDecorView().getWindowInsetsController();
                if (controller != null) {
                    int bars = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                    controller.setSystemBarsAppearance(ui.dark ? 0 : bars, bars);
                }
            } else {
                int bars = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                if (Build.VERSION.SDK_INT >= 26) bars |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                window.getDecorView().setSystemUiVisibility(ui.dark ? 0 : bars);
            }
        }
        return dialog;
    }

    private LinearLayout choices(String selection, java.util.function.Consumer<String> update) {
        LinearLayout row = ui.row();
        boolean directSelected = selection.equals("direct");
        Button direct = ui.segment("Direct", Icon.DIRECT, directSelected, true, () -> update.accept("direct"));
        Button indirect = ui.segment("Indirect", Icon.INDIRECT, !directSelected, false, () -> update.accept("indirect"));
        ui.weight(row, direct, 0);
        ui.weight(row, indirect, -1);
        return row;
    }

    private void replaceChoices(LinearLayout holder, String selection, java.util.function.Consumer<String> update) {
        holder.removeAllViews();
        ui.add(holder, choices(selection, update));
    }

    private void stopTimerDialog(String selection) {
        Time.Timer timer = store.timer();
        if (timer == null) return;
        stopType = selection;
        LinearLayout content = ui.card(18, ui.elevated, 18);
        LinearLayout heading = ui.column(0);
        ui.add(heading, ui.text("Save timer as", 22));
        String elapsed = Time.duration(Time.elapsed(timer, Instant.now()));
        ui.add(heading, ui.muted(elapsed + " will be added to the selected block type.", 14));
        ui.add(content, heading);
        LinearLayout options = ui.column(0);
        java.util.function.Consumer<String> update = new java.util.function.Consumer<>() {
            @Override public void accept(String selected) {
                stopType = selected;
                replaceChoices(options, selected, this);
            }
        };
        replaceChoices(options, selection, update);
        ui.add(content, options);
        TextView validation = validationMessage(content);
        Dialog[] dialog = new Dialog[1];
        LinearLayout actions = ui.row();
        actions.setGravity(Gravity.END);
        actions.addView(ui.button("Cancel", TEXT, () -> dialog[0].dismiss()));
        actions.addView(ui.button("Save", FILLED, () -> {
            try {
                store.stop(stopType);
                dialog[0].dismiss();
                backup.queueAutoBackup();
                render(true);
            } catch (RuntimeException failure) {
                showValidation(validation, message(failure));
            }
        }));
        ((LinearLayout.LayoutParams) actions.getChildAt(1).getLayoutParams()).setMarginStart(ui.dp(8));
        ui.add(content, actions);
        dialog[0] = sheet(content);
        dialog[0].setOnDismissListener(unused -> stopType = null);
    }

    private TextView validationMessage(LinearLayout content) {
        TextView error = ui.text("", 14, ui.error, false);
        error.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        error.setVisibility(View.GONE);
        ui.add(content, error);
        return error;
    }

    private void showValidation(TextView error, String message) {
        error.setText(message);
        error.setVisibility(View.VISIBLE);
    }

    private final class EditorSession {
        private final Time.Block block;
        private LocalDate date;
        private LocalTime start;
        private LocalTime end;
        private String type;
        private Dialog dialog;

        EditorSession(Time.Block block, LocalDate date, LocalTime start, LocalTime end, String type) {
            this.block = block;
            this.date = date;
            this.start = start;
            this.end = end;
            this.type = type;
        }

        Bundle saveState() {
            Bundle state = new Bundle();
            state.putLong("id", block == null ? 0 : block.id);
            state.putString("date", date.toString());
            state.putString("start", start.toString());
            state.putString("end", end.toString());
            state.putString("type", type);
            return state;
        }

        void show() {
            LinearLayout content = ui.card(18, ui.elevated, 18);
            LinearLayout fields = ui.column(12);
            ui.add(content, ui.text(block == null ? "Add block" : "Edit block", 22));
            LinearLayout typeHolder = ui.column(0);
            java.util.function.Consumer<String> selectType = new java.util.function.Consumer<>() {
                @Override public void accept(String selected) {
                    type = selected;
                    replaceChoices(typeHolder, type, this);
                }
            };
            selectType.accept(type);
            ui.add(fields, typeHolder);

            Button dateField = ui.button("", OUTLINED, () -> chooseDate());
            ui.label(dateField, "Date: " + date.format(dateFormat("yMMMd")), Icon.CALENDAR);
            dateField.setTag("date");
            ui.add(fields, dateField);
            Button startField = ui.button("", OUTLINED, () -> chooseTime(true));
            ui.label(startField, "Start: " + start.format(dateFormat("jm")), Icon.CLOCK);
            startField.setTag("start");
            ui.add(fields, startField);
            Button endField = ui.button("", OUTLINED, () -> chooseTime(false));
            ui.label(endField, "End: " + end.format(dateFormat("jm")), Icon.CLOCK);
            endField.setTag("end");
            ui.add(fields, endField);

            ui.add(content, fields);
            TextView error = validationMessage(content);
            LinearLayout actions = ui.row();
            if (block != null) {
                Button delete = ui.button("Delete", TEXT, () -> {
                    try {
                        store.delete(block.id);
                        finish();
                    } catch (RuntimeException failure) {
                        showValidation(error, message(failure));
                    }
                });
                delete.setTextColor(ui.error);
                actions.addView(delete);
            }
            if (block != null) ui.weight(actions, new View(MainActivity.this), 0);
            actions.addView(ui.button("Cancel", TEXT, () -> dialog.dismiss()));
            actions.addView(ui.button("Save", FILLED, () -> {
                try {
                    Time.Block input = Time.manual(date.toString(), start, end, type);
                    store.save(block == null ? input : Time.withId(input, block.id));
                    finish();
                } catch (RuntimeException failure) {
                    showValidation(error, message(failure));
                }
            }));
            ((LinearLayout.LayoutParams) actions.getChildAt(actions.getChildCount() - 1).getLayoutParams()).setMarginStart(ui.dp(8));
            ui.add(content, actions);
            dialog = sheet(content);
            editor = this;
            dialog.setOnDismissListener(unused -> {
                if (editor == this) editor = null;
            });
        }

        private void finish() {
            dialog.dismiss();
            backup.queueAutoBackup();
            render(true);
        }

        private void chooseDate() {
            new DatePickerDialog(MainActivity.this, (view, year, month, day) -> {
                date = LocalDate.of(year, month + 1, day);
                Button field = (Button) dialog.getWindow().getDecorView().findViewWithTag("date");
                ui.label(field, "Date: " + date.format(dateFormat("yMMMd")), Icon.CALENDAR);
            }, date.getYear(), date.getMonthValue() - 1, date.getDayOfMonth()).show();
        }

        private void chooseTime(boolean isStart) {
            LocalTime selected = isStart ? start : end;
            new TimePickerDialog(MainActivity.this, (view, hour, minute) -> {
                LocalTime time = LocalTime.of(hour, minute);
                if (isStart) start = time;
                else end = time;
                String key = isStart ? "start" : "end";
                Button field = (Button) dialog.getWindow().getDecorView().findViewWithTag(key);
                ui.label(field, (isStart ? "Start: " : "End: ") + time.format(dateFormat("jm")), Icon.CLOCK);
            }, selected.getHour(), selected.getMinute(), false).show();
        }
    }

    private final class RefreshScroll extends ScrollView {
        private final Runnable refresh;
        private float started;
        private boolean atTop;
        private boolean pulling;

        RefreshScroll(Runnable refresh) {
            super(MainActivity.this);
            this.refresh = refresh;
        }

        @Override public boolean onInterceptTouchEvent(MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN -> {
                    started = event.getY();
                    atTop = !canScrollVertically(-1);
                    pulling = false;
                }
                case MotionEvent.ACTION_MOVE -> {
                    if (atTop && event.getY() - started > ui.dp(18)) {
                        pulling = true;
                        return true;
                    }
                }
                default -> {}
            }
            return super.onInterceptTouchEvent(event);
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            if (!pulling) return super.onTouchEvent(event);
            if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                pulling = false;
                if (event.getY() - started > ui.dp(72)) post(refresh);
            } else if (event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                pulling = false;
            }
            return true;
        }
    }
}
