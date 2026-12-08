package org.lecturecompressor;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.DocumentsContract;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.MediaController;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.VideoView;

import androidx.annotation.OptIn;
import androidx.media3.common.util.UnstableApi;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.HashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

import static org.lecturecompressor.QueueStore.State;

@OptIn(markerClass = UnstableApi.class)
public final class MainActivity extends Activity {
    private static final int PICK_VIDEO = 61;
    private static final int PICK_FOLDER = 62;
    private static final int NOTIFICATIONS = 63;
    private static final int[] TABS = {R.string.home, R.string.tools, R.string.queue, R.string.history, R.string.settings};
    private static final String[] ICONS = {"home", "tools", "queue", "history", "settings"};
    static final int[] LEVELS = {R.string.highest, R.string.high, R.string.balanced, R.string.strong, R.string.extreme};
    private static final int[] LEVEL_DESCRIPTIONS = {R.string.highest_desc, R.string.high_desc,
            R.string.balanced_desc, R.string.strong_desc, R.string.extreme_desc};

    ScreenStyle style;
    private QueueStore queue;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final List<Draft> drafts = new ArrayList<>();
    private final Map<String, JobProgressView> active = new HashMap<>();
    private ScrollView scroll;
    private LinearLayout page;
    private LinearLayout root;
    private int tab;
    private int pickerTool;
    private int historyLimit = 25;
    private boolean analyzing;
    private volatile long analysisVersion;
    private boolean showDraft;
    private boolean submitting;
    private boolean hevc;
    private long queueRevision = -1;
    private Consumer<String> pickedFolder;

    @Override protected void attachBaseContext(Context base) {
        super.attachBaseContext(UiLocale.context(base));
    }

    @Override protected void onCreate(Bundle saved) {
        var preferences = UiLocale.preferences(this);
        boolean dark = switch (preferences.getString("theme", "system")) {
            case "dark" -> true;
            case "light" -> false;
            default -> (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                    == Configuration.UI_MODE_NIGHT_YES;
        };
        setTheme(dark ? R.style.AppThemeDark : R.style.AppTheme);
        super.onCreate(saved);
        style = new ScreenStyle(this, dark);
        queue = ((LectureApplication) getApplication()).queue;
        io.execute(() -> {
            try {
                boolean supported = VideoInspector.hasHardwareHevc();
                runOnUiThread(() -> {
                    hevc = supported;
                    if (showDraft && !analyzing && !isDestroyed()) render(true);
                });
            } catch (RuntimeException ignored) {
                // H.264 remains the automatic choice if codec capabilities cannot be queried.
            }
        });
        if (saved != null) {
            tab = saved.getInt("tab");
            pickerTool = saved.getInt("pickerTool");
        }
        if (getLastNonConfigurationInstance() instanceof Retained retained) {
            drafts.addAll(retained.drafts());
            showDraft = retained.showDraft() && !drafts.isEmpty();
        }
        if (getIntent().getBooleanExtra("open_queue", false)) {
            tab = 2;
            showDraft = false;
            getIntent().removeExtra("open_queue");
        }
        render(false);
    }

    private record Retained(List<Draft> drafts, boolean showDraft) {}

    @Override public Object onRetainNonConfigurationInstance() {
        return new Retained(new ArrayList<>(drafts), showDraft);
    }

    @Override public void onConfigurationChanged(Configuration configuration) {
        super.onConfigurationChanged(configuration);
        if (page != null && page.getLayoutParams() instanceof FrameLayout.LayoutParams params) {
            params.width = configuration.screenWidthDp > 690 ? style.dp(674) : -1;
            page.setLayoutParams(params);
        }
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (intent.getBooleanExtra("open_queue", false)) selectTab(2);
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        out.putInt("tab", tab);
        out.putInt("pickerTool", pickerTool);
        super.onSaveInstanceState(out);
    }

    @Override protected void onResume() {
        super.onResume();
        handler.post(ticker);
    }

    @Override protected void onPause() {
        handler.removeCallbacks(ticker);
        super.onPause();
    }

    @Override protected void onDestroy() {
        io.shutdown();
        super.onDestroy();
    }

    @Override public void onBackPressed() {
        if (showDraft) {
            closeDraft();
        } else if (tab != 0) {
            selectTab(0);
        } else {
            super.onBackPressed();
        }
    }

    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            if (!showDraft && (tab == 2 || tab == 3)) {
                if (queueRevision != queue.revision()) render(true);
                var progress = queue.progress();
                var current = active.get(progress.id());
                if (current != null) current.update(progress);
            }
            handler.postDelayed(this, 700);
        }
    };

    private void selectTab(int index) {
        tab = index;
        showDraft = false;
        render(false);
    }

    void render(boolean preserveScroll) {
        int previous = preserveScroll && scroll != null ? scroll.getScrollY() : 0;
        queueRevision = queue.revision();
        active.clear();
        root = style.column();
        root.setBackgroundColor(style.background);
        root.setLayoutDirection(UiLocale.arabic(this) ? View.LAYOUT_DIRECTION_RTL : View.LAYOUT_DIRECTION_LTR);
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT < 30) {
            getWindow().getDecorView().setSystemUiVisibility(style.dark ? 0
                    : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        }
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                var controller = view.getWindowInsetsController();
                if (controller != null) {
                    int mask = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                            | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                    controller.setSystemBarsAppearance(style.dark ? 0 : mask, mask);
                }
                var cutout = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                if (Build.VERSION.SDK_INT >= 35) {
                    root.setPadding(cutout.left, cutout.top, cutout.right, cutout.bottom);
                }
            }
            return insets;
        });
        root.addView(header());

        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        scroll.setVerticalScrollBarEnabled(false);
        var centering = new FrameLayout(this);
        page = style.column();
        style.pad(page, 18, 14, 18, 24);
        int width = getResources().getConfiguration().screenWidthDp;
        centering.addView(page, new FrameLayout.LayoutParams(width > 690 ? style.dp(674) : -1,
                -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL));
        scroll.addView(centering);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        if (showDraft) {
            if (analyzing) {
                var card = style.card();
                var spinner = new ProgressBar(this);
                var params = new LinearLayout.LayoutParams(style.dp(28), style.dp(28));
                params.gravity = Gravity.CENTER_HORIZONTAL;
                card.addView(spinner, params);
                var label = style.text(getText(R.string.analysis), 16, style.text, true);
                label.setGravity(Gravity.CENTER);
                card.addView(label);
                page.addView(card);
            } else {
                renderDraft();
            }
            if (!analyzing && !drafts.isEmpty()) root.addView(exportFooter());
        } else {
            switch (tab) {
                case 0 -> renderHome();
                case 1 -> renderTools();
                case 2 -> renderQueue(false);
                case 3 -> renderQueue(true);
                case 4 -> renderSettings();
                default -> throw new IllegalStateException("Invalid tab");
            }
            root.addView(navigation());
        }
        setContentView(root);
        root.requestApplyInsets();
        if (previous > 0) scroll.post(() -> scroll.scrollTo(0, previous));
    }

    private View header() {
        var header = style.row();
        style.pad(header, 18, 9, 18, 9);
        var mark = showDraft ? style.button(getText(R.string.back), false, this::closeDraft) : style.icon("board", style.accent);
        var iconParams = new LinearLayout.LayoutParams(showDraft ? -2 : style.dp(35), style.dp(49));
        iconParams.setMarginEnd(style.dp(10));
        header.addView(mark, iconParams);
        int title = showDraft ? drafts.size() > 1 ? R.string.draft_batch : R.string.draft_title
                : tab == 0 ? R.string.app_name : TABS[tab];
        header.addView(style.text(getText(title), 23, style.text, true),
                new LinearLayout.LayoutParams(0, -2, 1));
        if (!showDraft && tab == 0) {
            var lock = style.icon("lock", style.accent);
            style.pad(lock, 9, 9, 9, 9);
            lock.setBackground(style.shape(style.tint, 13, 0));
            header.addView(lock, new LinearLayout.LayoutParams(style.dp(37), style.dp(37)));
        }
        return header;
    }

    private View navigation() {
        var wrapper = style.column();
        wrapper.setBackgroundColor(style.surface);
        style.line(wrapper);
        var nav = style.row();
        style.pad(nav, 5, 4, 5, 4);
        for (int i = 0; i < TABS.length; i++) {
            int index = i;
            boolean selected = index == tab;
            var item = style.column();
            item.setGravity(Gravity.CENTER);
            style.pad(item, 1, 5, 1, 5);
            var icon = style.icon(ICONS[i], selected ? style.accent : style.secondary);
            item.addView(icon, new LinearLayout.LayoutParams(style.dp(21), style.dp(21)));
            style.gap(item, 3);
            var label = style.text(getText(TABS[i]), 11, selected ? style.accent : style.secondary, selected);
            label.setGravity(Gravity.CENTER);
            item.addView(label);
            item.setContentDescription(getText(TABS[i]));
            item.setSelected(selected);
            style.clickable(item, selected ? style.tint : style.surface, 14, () -> selectTab(index));
            nav.addView(item, new LinearLayout.LayoutParams(0, -2, 1));
        }
        wrapper.addView(nav);
        return wrapper;
    }

    private void renderHome() {
        var hero = style.column();
        var background = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0xff0a4f45, style.hero, 0xff103831});
        background.setCornerRadius(style.dp(26));
        hero.setBackground(background);
        style.pad(hero, 20, 19, 20, 20);
        var heading = style.row();
        var title = style.text(getText(R.string.hero_title), 32, style.heroText, true);
        heading.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        var icon = style.icon("board", 0xffa9f4de);
        style.pad(icon, 14, 14, 14, 14);
        icon.setBackground(style.shape(0xff23685c, 20, 0xff488a7b));
        var iconParams = new LinearLayout.LayoutParams(style.dp(65), style.dp(65));
        iconParams.setMarginStart(style.dp(10));
        heading.addView(icon, iconParams);
        hero.addView(heading);
        style.gap(hero, 10);
        hero.addView(style.text(getText(R.string.hero_copy), 15, style.pale, false));
        style.gap(hero, 22);
        var primary = style.button(getText(R.string.pick_one), 0xffbdf2e1, 0xff0b372e, () -> pick(0, false));
        primary.setMinHeight(style.dp(58));
        primary.setTextSize(17);
        hero.addView(primary);
        style.gap(hero, 9);
        hero.addView(style.button(getText(R.string.pick_batch), 0xff235d52, style.heroText, () -> pick(0, true)));
        page.addView(hero);
        style.gap(page, 22);
        page.addView(style.text(getText(R.string.quick_tools), 21, style.text, true));
        style.gap(page, 10);
        toolGrid();
        style.gap(page, 14);
        aboutPrivacy();
    }

    private void renderTools() {
        toolGrid();
        style.gap(page, 12);
        page.addView(style.button(getText(R.string.pick_batch), true, () -> pick(0, true)));
    }

    private void toolGrid() {
        var one = style.row();
        style.addWeighted(one, tool("trim", R.string.tool_trim, R.string.tool_trim_desc, 1), true);
        style.addWeighted(one, tool("silent", R.string.tool_silent, R.string.tool_silent_desc, 2), false);
        page.addView(one);
        style.gap(page, 8);
        var two = style.row();
        style.addWeighted(two, tool("audio", R.string.tool_audio, R.string.tool_audio_desc, 3), true);
        style.addWeighted(two, tool("convert", R.string.tool_convert, R.string.tool_convert_desc, 4), false);
        page.addView(two);
    }

    private View tool(String name, int title, int body, int tool) {
        var tile = style.card();
        var icon = style.icon(name, style.accent);
        style.pad(icon, 8, 8, 8, 8);
        icon.setBackground(style.shape(style.tint, 12, 0));
        tile.addView(icon, new LinearLayout.LayoutParams(style.dp(39), style.dp(39)));
        style.gap(tile, 8);
        tile.addView(style.text(getText(title), 16, style.text, true));
        style.gap(tile, 3);
        tile.addView(style.text(getText(body), 12, style.secondary, false));
        tile.setMinimumHeight(style.dp(128));
        style.clickable(tile, style.surface, 20, () -> pick(tool, false));
        tile.setContentDescription(getString(title) + ". " + getString(body));
        return tile;
    }

    private void aboutPrivacy() {
        var card = style.card();
        var row = style.row();
        var icon = style.icon("lock", style.accent);
        var params = new LinearLayout.LayoutParams(style.dp(25), style.dp(25));
        params.setMarginEnd(style.dp(10));
        row.addView(icon, params);
        row.addView(style.text(getText(R.string.privacy_title), 15, style.text, true));
        card.addView(row);
        style.gap(card, 5);
        card.addView(style.text(getText(R.string.privacy_copy), 13, style.secondary, false));
        page.addView(card);
    }

    private void pick(int tool, boolean multiple) {
        pickerTool = tool;
        var intent = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .setType("video/*").addCategory(Intent.CATEGORY_OPENABLE)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, multiple).putExtra(Intent.EXTRA_LOCAL_ONLY, true);
        try {
            startActivityForResult(intent, PICK_VIDEO);
        } catch (RuntimeException error) {
            toast(R.string.no_handler);
        }
    }

    void folder(Consumer<String> consumer) {
        pickedFolder = consumer;
        var intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                        | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
                .putExtra(Intent.EXTRA_LOCAL_ONLY, true);
        try {
            startActivityForResult(intent, PICK_FOLDER);
        } catch (RuntimeException error) {
            pickedFolder = null;
            toast(R.string.no_handler);
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == PICK_FOLDER) {
            var consumer = pickedFolder;
            pickedFolder = null;
            if (result != RESULT_OK || data == null || data.getData() == null || consumer == null) return;
            Uri folder = data.getData();
            String authority = folder.getAuthority();
            if (!"com.android.externalstorage.documents".equals(authority)) {
                toast(R.string.local_folder_only);
                return;
            }
            try {
                getContentResolver().takePersistableUriPermission(folder,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                consumer.accept(folder.toString());
            } catch (SecurityException error) {
                toast(R.string.grant_failed);
            }
            return;
        }
        if (request != PICK_VIDEO || result != RESULT_OK || data == null) return;
        var inputs = new LinkedHashSet<Uri>();
        if (data.getData() != null) inputs.add(data.getData());
        ClipData clips = data.getClipData();
        if (clips != null) {
            for (int i = 0; i < clips.getItemCount(); i++) {
                Uri uri = clips.getItemAt(i).getUri();
                if (uri != null) inputs.add(uri);
            }
        }
        if (inputs.isEmpty()) return;
        analyze(inputs, pickerTool);
    }

    private void closeDraft() {
        analysisVersion++;
        analyzing = false;
        showDraft = false;
        clearDrafts();
        render(false);
    }

    private void analyze(Iterable<Uri> inputs, int tool) {
        clearDrafts();
        long version = ++analysisVersion;
        analyzing = true;
        showDraft = true;
        render(false);
        io.execute(() -> {
            List<Draft> results = new ArrayList<>();
            int errors = 0;
            int grants = 0;
            int multiple = 0;
            int withoutAudio = 0;
            for (Uri uri : inputs) {
                if (isDestroyed() || version != analysisVersion) break;
                if (!OutputFiles.isLocalDocument(uri)) {
                    grants++;
                    continue;
                }
                try {
                    getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                } catch (SecurityException error) {
                    grants++;
                    continue;
                }
                try {
                    boolean motion = tool != 3
                            && queue.jobs().stream().noneMatch(job -> job.state().active())
                            && getSystemService(PowerManager.class).getCurrentThermalStatus() < PowerManager.THERMAL_STATUS_SEVERE;
                    var source = VideoInspector.inspect(this, uri, motion);
                    var options = Planner.Options.defaults();
                    if (tool == 2) options = options.withMode(Planner.Mode.SILENT);
                    if (tool == 3) {
                        if (!source.hasAudio()) {
                            withoutAudio++;
                            continue;
                        }
                        options = options.withMode(Planner.Mode.AUDIO);
                    }
                    results.add(new Draft(uri, source, options));
                } catch (VideoInspector.MultipleTracksException error) {
                    multiple++;
                } catch (IOException | RuntimeException error) {
                    errors++;
                }
            }
            int failed = errors;
            int unavailable = grants;
            int ambiguous = multiple;
            int silent = withoutAudio;
            runOnUiThread(() -> {
                if (isDestroyed() || version != analysisVersion) return;
                drafts.clear();
                drafts.addAll(results);
                analyzing = false;
                for (Uri uri : inputs) releaseUnreferenced(uri.toString());
                boolean onDraft = showDraft;
                if (drafts.isEmpty()) showDraft = false;
                render(false);
                if (failed > 0) toast(R.string.analysis_failed);
                if (unavailable > 0) toast(R.string.grant_failed);
                if (ambiguous > 0) toast(R.string.multiple_tracks);
                if (silent > 0) toast(R.string.no_audio);
                if (onDraft && drafts.size() == 1 && (tool == 1 || tool == 4)) {
                    var form = new ExportForm(this, drafts.get(0));
                    if (tool == 1) form.quickTrim();
                    else form.open();
                }
            });
        });
    }

    private void renderDraft() {
        if (drafts.isEmpty()) return;
        boolean batch = drafts.size() > 1;
        long estimated = 0;
        long source = 0;
        boolean known = true;
        long minimumSpace = batchSpaceRequired();
        for (Draft draft : drafts) {
            var plan = draft.plan(hevc);
            estimated += plan.estimatedBytes();
            source += draft.source.bytes();
            known &= draft.source.bytes() > 0;
        }
        var summary = style.card();
        summary.setBackground(style.shape(style.tint, 21, 0));
        summary.addView(style.text(getText(batch ? R.string.estimate_batch : R.string.estimate),
                14, style.secondary, true));
        summary.addView(style.text(UiLocale.bytes(this, estimated), 32, style.accent, true));
        if (known && estimated < source) {
            summary.addView(style.text(getString(R.string.estimated_saving,
                    UiLocale.percent(this, 100.0 * (source - estimated) / source)), 14, style.accent, false));
        }
        style.gap(summary, 6);
        addRow(summary, R.string.free_space, UiLocale.bytes(this, OutputFiles.free(this)));
        page.addView(summary);
        if (OutputFiles.free(this) < minimumSpace) {
            boxWarning(page, getString(R.string.storage_short, UiLocale.bytes(this, minimumSpace)));
        }
        style.gap(page, 12);

        if (batch) {
            page.addView(style.text(getString(R.string.selected_count, drafts.size()), 19, style.text, true));
            style.gap(page, 8);
            page.addView(style.button(getText(R.string.batch_level), false,
                    () -> chooseLevel(drafts.get(0).options.level(), level -> {
                        for (Draft draft : drafts) draft.options = draft.options.withLevel(level);
                        render(true);
                    })));
            for (Draft draft : drafts) {
                style.gap(page, 8);
                var card = style.card();
                card.addView(style.text(sourceName(draft.source), 16, style.text, true));
                addRow(card, R.string.estimate, UiLocale.bytes(this, draft.plan(hevc).estimatedBytes()));
                style.gap(card, 6);
                card.addView(style.button(getText(LEVELS[draft.options.level().ordinal()]), false,
                        () -> chooseLevel(draft.options.level(), result -> {
                            draft.options = draft.options.withLevel(result);
                            render(true);
                        })));
                style.gap(card, 5);
                var buttons = style.row();
                style.addWeighted(buttons, style.button(getText(R.string.preview), false,
                        () -> preview(draft.uri, draft.source, false)), true);
                style.addWeighted(buttons, style.button(getText(R.string.expand_advanced), false,
                        () -> new ExportForm(this, draft).open()), false);
                card.addView(buttons);
                style.gap(card, 5);
                card.addView(style.button(getText(R.string.remove_video), false, () -> {
                    drafts.remove(draft);
                    releaseUnreferenced(draft.uri.toString());
                    releaseUnreferenced(draft.options.destination());
                    render(true);
                }));
                page.addView(card);
            }
        } else {
            Draft draft = drafts.get(0);
            var plan = draft.plan(hevc);
            page.addView(sourceCard(draft.source));
            style.gap(page, 12);
            if (plan.video()) {
                page.addView(style.text(getText(R.string.levels), 19, style.text, true));
                style.gap(page, 8);
                page.addView(levelCard(draft));
                style.gap(page, 10);
                var info = style.card();
                addRow(info, R.string.result, resolution(plan.width(), plan.height()) + " · "
                        + UiLocale.codec(plan.videoMime()));
                addRow(info, R.string.fps, fps(plan.fps()));
                page.addView(info);
            }
            if (plan.severe()) boxWarning(page, getString(R.string.warning_severe));
            if (plan.missesTarget()) boxWarning(page, getString(R.string.warning_target));
            if (plan.alreadyCompact()) boxWarning(page, getString(R.string.warning_compact));
            if (plan.couldGrow()) boxWarning(page, getString(R.string.warning_larger));
            if (draft.source.bytes() <= 0) boxWarning(page, getString(R.string.warning_missing_size));
            if (Planner.HEVC.equals(plan.videoMime()) && plan.video()) {
                boxWarning(page, getString(R.string.warning_hevc));
            }
            if (draft.source.hasHdr() && plan.video()) boxWarning(page, getString(R.string.warning_hdr));
            style.gap(page, 10);
            var buttons = style.row();
            style.addWeighted(buttons, style.button(getText(R.string.preview), false,
                    () -> preview(draft.uri, draft.source, false)), true);
            style.addWeighted(buttons, style.button(getText(R.string.expand_advanced), false,
                    () -> new ExportForm(this, draft).open()), false);
            page.addView(buttons);
        }
    }

    private View exportFooter() {
        var footer = style.column();
        footer.setBackgroundColor(style.surface);
        style.pad(footer, 18, 8, 18, 8);
        int start = drafts.size() > 1 ? R.string.start_batch : drafts.get(0).options.mode() == Planner.Mode.AUDIO
                ? R.string.start_audio : R.string.start;
        var button = style.button(getText(start), true, this::confirmEnqueue);
        button.setEnabled(!submitting);
        footer.addView(button);
        return footer;
    }

    private View levelCard(Draft draft) {
        var card = style.card();
        for (int i = 0; i < LEVELS.length; i++) {
            Planner.Level level = Planner.Level.values()[i];
            boolean selected = level == draft.options.level();
            var row = style.row();
            style.pad(row, 8, 7, 8, 7);
            var mark = style.text(selected ? "◉" : "○", 20, style.accent, true);
            row.addView(mark, new LinearLayout.LayoutParams(style.dp(28), -2));
            var labels = style.column();
            labels.addView(style.text(getText(LEVELS[i]), 15, style.text, true));
            labels.addView(style.text(getText(LEVEL_DESCRIPTIONS[i]), 12, style.secondary, false));
            row.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
            row.setSelected(selected);
            row.setContentDescription(getString(LEVELS[i]) + ". " + getString(LEVEL_DESCRIPTIONS[i]));
            style.clickable(row, selected ? style.tint : style.surface, 11, () -> {
                draft.options = draft.options.withLevel(level);
                render(true);
            });
            card.addView(row);
            if (i != LEVELS.length - 1) style.gap(card, 3);
        }
        return card;
    }

    private void chooseLevel(Planner.Level initial, Consumer<Planner.Level> selected) {
        CharSequence[] labels = new CharSequence[LEVELS.length];
        for (int i = 0; i < labels.length; i++) labels[i] = getText(LEVELS[i]);
        new AlertDialog.Builder(this).setTitle(R.string.individual_level)
                .setSingleChoiceItems(labels, initial.ordinal(), (dialog, index) -> {
                    dialog.dismiss();
                    selected.accept(Planner.Level.values()[index]);
                }).setNegativeButton(R.string.cancel, null).show();
    }

    private LinearLayout sourceCard(Planner.Source source) {
        var card = style.card();
        card.addView(style.text(sourceName(source), 18, style.text, true));
        style.gap(card, 5);
        addRow(card, R.string.source_size, UiLocale.bytes(this, source.bytes()));
        addRow(card, R.string.duration, UiLocale.duration(source.durationMs()));
        addRow(card, R.string.resolution, resolution(source.width(), source.height()));
        addRow(card, R.string.fps, fps(source.fps()));
        addRow(card, R.string.codec, UiLocale.codec(source.videoMime()));
        addRow(card, R.string.bitrate, UiLocale.bitrate(this, source.videoBps()));
        addRow(card, R.string.audio, source.hasAudio() ? getString(R.string.audio_details,
                UiLocale.codec(source.audioMime()), source.channels(), source.sampleRate()) : getString(R.string.no_audio));
        if (source.audioBps() > 0) addRow(card, R.string.audio_bitrate, UiLocale.bitrate(this, source.audioBps()));
        return card;
    }

    private long batchSpaceRequired() {
        long saved = 0;
        long peak = 0;
        for (Draft draft : drafts) {
            long estimate = draft.plan(hevc).estimatedBytes();
            String folder = draft.options.destination();
            peak = Math.max(peak, saved + CompressionService.requiredBytes(estimate, folder));
            if (OutputFiles.sameVolume(folder)) saved += estimate;
        }
        return peak;
    }

    private void confirmEnqueue() {
        if (submitting) return;
        boolean larger = false;
        boolean severe = false;
        boolean missesTarget = false;
        boolean unknown = false;
        if (OutputFiles.free(this) < batchSpaceRequired()) {
            toast(R.string.problem_space);
            return;
        }
        for (Draft draft : drafts) {
            var plan = draft.plan(hevc);
            severe |= plan.severe();
            missesTarget |= plan.missesTarget();
            larger |= plan.couldGrow();
            unknown |= draft.source.bytes() <= 0;
        }
        if (!larger && !severe && !missesTarget && !unknown) {
            enqueue();
            return;
        }
        var lines = new ArrayList<String>();
        if (larger) lines.add(getString(R.string.warning_larger));
        if (severe) lines.add(getString(R.string.warning_severe));
        if (missesTarget) lines.add(getString(R.string.warning_target));
        if (unknown) lines.add(getString(R.string.warning_missing_size));
        new AlertDialog.Builder(this).setTitle(R.string.warning_title).setMessage(String.join("\n\n", lines))
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.continue_action, (dialog, which) -> enqueue()).show();
    }

    private void enqueue() {
        if (submitting) return;
        var jobs = new ArrayList<QueueStore.Job>();
        for (Draft draft : drafts) {
            jobs.add(QueueStore.Job.newJob(draft.uri, draft.source, draft.options, draft.plan(hevc).couldGrow()));
        }
        submitting = true;
        io.execute(() -> {
            try {
                queue.add(jobs);
                runOnUiThread(() -> {
                    submitting = false;
                    if (isDestroyed()) return;
                    drafts.clear();
                    selectTab(2);
                    toast(R.string.queued);
                    startQueue(true);
                });
            } catch (IOException error) {
                runOnUiThread(() -> {
                    submitting = false;
                    toast(R.string.problem_queue);
                });
            }
        });
    }

    private void renderQueue(boolean history) {
        if (!queue.readable()) boxWarning(page, getString(R.string.problem_queue));
        List<QueueStore.Job> jobs = queue.jobs().stream()
                .filter(job -> job.state().pending() != history).collect(java.util.stream.Collectors.toList());
        if (jobs.isEmpty()) {
            if (!history && !queue.jobs().isEmpty()) {
                var last = queue.jobs().get(queue.jobs().size() - 1);
                if (!last.state().pending()) {
                    page.addView(style.button(getString(R.string.last_operation, getString(UiLocale.state(last.state()))),
                            true, () -> selectTab(3)));
                    style.gap(page, 12);
                }
            }
            var card = style.card();
            card.addView(style.text(getText(history ? R.string.history_empty : R.string.queue_empty),
                    20, style.text, true));
            style.gap(card, 5);
            card.addView(style.text(getText(history ? R.string.history_empty_desc : R.string.queue_empty_desc),
                    14, style.secondary, false));
            if (!history) {
                style.gap(card, 10);
                card.addView(style.button(getText(R.string.pick_one), true, () -> pick(0, false)));
            }
            page.addView(card);
            return;
        }
        page.addView(style.text(getText(history ? R.string.history_desc : R.string.queue_desc),
                15, style.secondary, false));
        style.gap(page, 10);
        if (!history) {
            if (jobs.stream().noneMatch(job -> job.state().active())) {
                page.addView(style.button(getText(R.string.resume_queue), true, () -> startQueue(true)));
                style.gap(page, 9);
            } else {
                page.addView(style.text(getText(R.string.queue_background), 13, style.accent, true));
                style.gap(page, 9);
            }
        }
        int visible = history ? Math.min(historyLimit, jobs.size()) : jobs.size();
        for (int i = 0; i < visible; i++) {
            QueueStore.Job job = jobs.get(history ? jobs.size() - i - 1 : i);
            page.addView(jobCard(job));
            style.gap(page, 10);
        }
        if (history && visible < jobs.size()) {
            page.addView(style.button(getText(R.string.show_more), false, () -> {
                historyLimit += 25;
                render(true);
            }));
        }
    }

    private View jobCard(QueueStore.Job job) {
        var card = style.card();
        card.addView(style.text(getText(UiLocale.state(job.state())), 13,
                job.state() == State.FAILED ? style.warning : style.accent, true));
        var title = style.text(sourceName(job.source()), 18, style.text, true);
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        card.addView(title);
        if (job.state().pending()) {
            if (job.state().active()) {
                var progress = new JobProgressView(card);
                active.put(job.id(), progress);
                var values = queue.progress();
                if (job.id().equals(values.id())) progress.update(values);
            }
            style.gap(card, 8);
            card.addView(style.button(getText(R.string.cancel), false, () -> cancelJob(job.id())));
        } else if (job.output() != null && job.state() == State.COMPLETE) {
            addRow(card, R.string.output_size, UiLocale.bytes(this, job.output().bytes()));
            style.gap(card, 5);
            var buttons = style.row();
            style.addWeighted(buttons, style.button(getText(R.string.compare), true, () -> compare(job)), true);
            style.addWeighted(buttons, style.button(getText(R.string.share), false, () -> openResult(job, true)), false);
            card.addView(buttons);
            style.gap(card, 5);
            card.addView(style.button(getText(R.string.forget), false, () -> forget(job)));
        } else {
            int problem = UiLocale.problem(job.problem());
            if (problem != 0) card.addView(style.text(getText(problem), 14, style.secondary, false));
            style.gap(card, 8);
            if (job.state() != State.DELETED) {
                var buttons = style.row();
                style.addWeighted(buttons, style.button(getText(R.string.retry), true, () -> retry(job)), true);
                style.addWeighted(buttons, style.button(getText(R.string.edit_retry), false, () -> {
                    drafts.clear();
                    drafts.add(new Draft(Uri.parse(job.input()), job.source(), job.options()));
                    showDraft = true;
                    render(false);
                    new ExportForm(this, drafts.get(0)).open();
                }), false);
                card.addView(buttons);
                style.gap(card, 5);
            }
            if (job.pendingUri().isEmpty()) {
                card.addView(style.button(getText(R.string.forget), false, () -> forget(job)));
            }
        }
        return card;
    }

    private final class JobProgressView {
        private final ProgressBar bar;
        private final TextView label;
        JobProgressView(LinearLayout card) {
            bar = new ProgressBar(MainActivity.this, null, android.R.attr.progressBarStyleHorizontal);
            bar.setMax(100);
            bar.setIndeterminate(true);
            bar.setProgressTintList(ColorStateList.valueOf(style.accent));
            card.addView(bar, new LinearLayout.LayoutParams(-1, style.dp(16)));
            label = style.text("", 13, style.secondary, false);
            card.addView(label);
        }
        void update(QueueStore.Progress progress) {
            int value = progress.percent();
            bar.setIndeterminate(value < 0);
            if (value >= 0) bar.setProgress(value, true);
            String time = progress.remainingMs() < 0 ? "" : " · "
                    + getString(R.string.eta, UiLocale.duration(progress.remainingMs()));
            label.setText(value < 0 ? "" : UiLocale.percent(MainActivity.this, value) + time);
        }
    }

    private void startQueue(boolean askNotifications) {
        if (getSystemService(PowerManager.class).getCurrentThermalStatus() >= PowerManager.THERMAL_STATUS_CRITICAL) {
            toast(R.string.problem_heat);
            return;
        }
        try {
            CompressionService.start(this);
            if (askNotifications && Build.VERSION.SDK_INT >= 33
                    && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                    && !UiLocale.preferences(this).getBoolean("notifications_asked", false)) {
                UiLocale.preferences(this).edit().putBoolean("notifications_asked", true).apply();
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, NOTIFICATIONS);
            }
        } catch (IllegalStateException | SecurityException error) {
            toast(R.string.problem_system);
        }
    }

    private void forget(QueueStore.Job job) {
        int question = job.state() == State.COMPLETE ? R.string.forget_keep_file : R.string.forget_prompt;
        confirm(question, R.string.forget, () -> perform(() -> {
            queue.forget(job.id());
            runOnUiThread(() -> {
                releaseUnreferenced(job.input());
                releaseUnreferenced(job.options().destination());
            });
        }));
    }

    private void clearDrafts() {
        List<Draft> previous = new ArrayList<>(drafts);
        drafts.clear();
        for (Draft draft : previous) {
            releaseUnreferenced(draft.uri.toString());
            releaseUnreferenced(draft.options.destination());
        }
    }

    void releaseUnreferenced(String raw) {
        if (raw.isEmpty() || isDestroyed() || analyzing) return;
        if (drafts.stream().anyMatch(draft -> raw.equals(draft.uri.toString())
                || raw.equals(draft.options.destination()))) return;
        if (queue.jobs().stream().anyMatch(job -> raw.equals(job.input())
                || raw.equals(job.options().destination()))) return;
        io.execute(() -> {
            try {
                var uri = Uri.parse(raw);
                for (var permission : getContentResolver().getPersistedUriPermissions()) {
                    if (!uri.equals(permission.getUri())) continue;
                    int flags = permission.isReadPermission() ? Intent.FLAG_GRANT_READ_URI_PERMISSION : 0;
                    if (permission.isWritePermission()) flags |= Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
                    if (flags != 0) getContentResolver().releasePersistableUriPermission(uri, flags);
                }
            } catch (RuntimeException ignored) {
                // Providers may revoke a permission before cleanup.
            }
        });
    }

    private void cancelJob(String id) {
        var job = queue.find(id);
        if (job == null || !job.state().pending()) return;
        if (job.state() == State.WAITING) {
            perform(() -> {
                if (!queue.cancelWaiting(id)) runOnUiThread(() -> cancelRunning(id));
            });
        } else {
            cancelRunning(id);
        }
    }

    private void cancelRunning(String id) {
        try {
            CompressionService.cancel(this, id);
        } catch (IllegalStateException | SecurityException error) {
            toast(R.string.problem_system);
        }
    }

    private void retry(QueueStore.Job job) {
        if (job.problem() == QueueStore.Problem.LARGER) {
            new AlertDialog.Builder(this).setTitle(R.string.warning_title).setMessage(R.string.warning_actual_larger)
                    .setNegativeButton(R.string.cancel, null)
                    .setPositiveButton(R.string.retry, (dialog, which) -> retry(job.id(), true)).show();
        } else {
            retry(job.id(), false);
        }
    }

    private void retry(String id, boolean larger) {
        perform(() -> {
            queue.retry(id, larger);
            runOnUiThread(() -> {
                if (!isDestroyed()) {
                    selectTab(2);
                    startQueue(false);
                }
            });
        });
    }

    private void compare(QueueStore.Job job) {
        QueueStore.Output out = job.output();
        var panel = style.column();
        style.pad(panel, 15, 10, 15, 10);
        panel.addView(style.text(out.name(), 18, style.text, true));
        style.gap(panel, 5);
        var stats = style.card();
        long original = job.source().bytes();
        addRow(stats, R.string.source_size, UiLocale.bytes(this, original));
        addRow(stats, R.string.output_size, UiLocale.bytes(this, out.bytes()));
        if (original > 0) {
            long delta = original - out.bytes();
            if (delta > 0) addRow(stats, R.string.saved_space, UiLocale.bytes(this, delta));
            stats.addView(style.text(getString(delta >= 0 ? R.string.actual_change : R.string.actual_grew,
                    UiLocale.percent(this, 100.0 * Math.abs(delta) / original)), 14, style.accent, true));
        }
        addRow(stats, R.string.elapsed, UiLocale.duration(out.elapsedMs()));
        addRow(stats, R.string.duration, UiLocale.duration(out.durationMs()));
        if (out.width() > 0) addRow(stats, R.string.resolution, resolution(out.width(), out.height()));
        addRow(stats, R.string.codec, UiLocale.codec(out.codec()));
        String folder = job.options().destination();
        String savedLocation = folder.isEmpty()
                ? (job.options().mode() == Planner.Mode.AUDIO ? "Music" : "Movies") + "/" + OutputFiles.SUBFOLDER
                : location(folder);
        addRow(stats, R.string.destination, savedLocation);
        panel.addView(stats);
        style.gap(panel, 8);
        panel.addView(style.text(getText(R.string.quality_compare), 13, style.secondary, false));
        style.gap(panel, 7);
        var previews = style.row();
        style.addWeighted(previews, style.button(getText(R.string.preview_source), false,
                () -> preview(Uri.parse(job.input()), job.source(), false)), true);
        style.addWeighted(previews, style.button(getText(R.string.preview_output), false,
                () -> preview(Uri.parse(out.uri()), job.source(), job.options().mode() == Planner.Mode.AUDIO)), false);
        panel.addView(previews);
        style.gap(panel, 7);
        var actions = style.row();
        style.addWeighted(actions, style.button(getText(R.string.open), false, () -> openResult(job, false)), true);
        style.addWeighted(actions, style.button(getText(R.string.share), true, () -> openResult(job, true)), false);
        panel.addView(actions);
        style.gap(panel, 7);
        var dialog = new AlertDialog.Builder(this).setTitle(R.string.compare).setView(inScroll(panel))
                .setNegativeButton(R.string.close, null).create();
        panel.addView(style.button(getText(R.string.delete), style.warningBackground, style.warning,
                () -> confirm(R.string.delete_prompt, R.string.delete, () -> perform(() -> {
                    if (!OutputFiles.deleteOwned(this, out.uri(), out.fingerprint(), true)) {
                        runOnUiThread(() -> toast(R.string.delete_failed));
                        return;
                    }
                    queue.change(job.id(), State.DELETED, QueueStore.Problem.NONE, "", null);
                    runOnUiThread(dialog::dismiss);
                }))));
        dialog.show();
    }

    private void openResult(QueueStore.Job job, boolean share) {
        Uri uri = Uri.parse(job.output().uri());
        String mime = OutputFiles.mime(job.options().mode());
        var intent = new Intent(share ? Intent.ACTION_SEND : Intent.ACTION_VIEW)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        intent.setClipData(ClipData.newRawUri(job.output().name(), uri));
        if (share) intent.setType(mime).putExtra(Intent.EXTRA_STREAM, uri);
        else intent.setDataAndType(uri, mime);
        try {
            startActivity(share ? Intent.createChooser(intent, getText(R.string.share)) : intent);
        } catch (RuntimeException error) {
            toast(R.string.no_handler);
        }
    }

    void preview(Uri uri, Planner.Source source, boolean audio) {
        var panel = style.column();
        style.pad(panel, 12, 6, 12, 6);
        var player = videoView(uri, audio ? 110 : source.height() > source.width() ? 330 : 235);
        panel.addView(player);
        var dialog = new AlertDialog.Builder(this).setTitle(sourceName(source)).setView(panel)
                .setNegativeButton(R.string.close, null).create();
        dialog.setOnDismissListener(ignored -> player.stopPlayback());
        dialog.show();
    }

    VideoView videoView(Uri uri, int height) {
        var video = new VideoView(this);
        video.setLayoutParams(new LinearLayout.LayoutParams(-1, style.dp(height)));
        var controls = new MediaController(this);
        video.setMediaController(controls);
        video.setOnErrorListener((player, what, extra) -> {
            toast(R.string.preview_error);
            return true;
        });
        video.setOnPreparedListener(player -> {
            video.seekTo(1);
            controls.show(0);
        });
        video.setVideoURI(uri);
        return video;
    }

    private void renderSettings() {
        var prefs = UiLocale.preferences(this);
        var appearance = style.card();
        appearance.addView(style.text(getText(R.string.theme), 17, style.text, true));
        style.gap(appearance, 7);
        var themes = style.row();
        String[] keys = {"system", "light", "dark"};
        int[] labels = {R.string.theme_system, R.string.theme_light, R.string.theme_dark};
        for (int i = 0; i < keys.length; i++) {
            String key = keys[i];
            style.addWeighted(themes, style.button(getText(labels[i]), key.equals(prefs.getString("theme", "system")),
                    () -> {
                        prefs.edit().putString("theme", key).apply();
                        recreate();
                    }), i < keys.length - 1);
        }
        appearance.addView(themes);
        style.gap(appearance, 13);
        appearance.addView(style.text(getText(R.string.language), 17, style.text, true));
        style.gap(appearance, 7);
        var languages = style.row();
        style.addWeighted(languages, style.button(getText(R.string.language_ar), UiLocale.arabic(this), () -> {
            prefs.edit().putString("language", "ar").apply();
            recreate();
        }), true);
        style.addWeighted(languages, style.button(getText(R.string.language_en), !UiLocale.arabic(this), () -> {
            prefs.edit().putString("language", "en").apply();
            recreate();
        }), false);
        appearance.addView(languages);
        page.addView(appearance);
        style.gap(page, 12);
        aboutPrivacy();
        style.gap(page, 12);
        var about = style.card();
        about.addView(style.text(getText(R.string.about), 17, style.text, true));
        style.gap(about, 6);
        about.addView(style.text(getText(R.string.about_copy), 14, style.secondary, false));
        style.gap(about, 7);
        about.addView(style.text(getText(R.string.continue_queue), 13, style.secondary, false));
        page.addView(about);
    }

    void addRow(LinearLayout parent, int key, String value) {
        var row = style.row();
        style.pad(row, 0, 4, 0, 4);
        row.addView(style.text(getText(key), 13, style.secondary, false),
                new LinearLayout.LayoutParams(0, -2, 1));
        var display = style.text(value, 13, style.text, true);
        display.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        style.pad(display, 8, 0, 0, 0);
        row.addView(display, new LinearLayout.LayoutParams(0, -2, 1));
        parent.addView(row);
    }

    void boxWarning(LinearLayout parent, String message) {
        style.gap(parent, 7);
        var view = style.text(message, 13, style.warning, true);
        style.pad(view, 12, 9, 12, 9);
        view.setBackground(style.shape(style.warningBackground, 11, 0));
        parent.addView(view);
    }

    String location(String destination) {
        if (destination.isEmpty()) return getString(R.string.default_output_path);
        Uri uri = Uri.parse(destination);
        String id = DocumentsContract.getTreeDocumentId(uri);
        return id.replace(':', '/');
    }

    String sourceName(Planner.Source source) {
        return source.name().isEmpty() ? getString(R.string.source_name_default) : source.name();
    }

    String fps(float fps) {
        return fps > 0 ? getString(R.string.fps_value, UiLocale.decimal(this, fps)) : getString(R.string.unknown);
    }

    static String resolution(int width, int height) { return width + " × " + height; }

    ScrollView inScroll(View child) {
        var scroll = new ScrollView(this);
        scroll.addView(child);
        return scroll;
    }

    private void confirm(int message, int action, Runnable confirmed) {
        new AlertDialog.Builder(this).setMessage(message).setNegativeButton(R.string.cancel, null)
                .setPositiveButton(action, (dialog, which) -> confirmed.run()).show();
    }

    private interface DiskAction { void run() throws IOException; }
    private void perform(DiskAction action) {
        io.execute(() -> {
            try {
                action.run();
            } catch (IOException | RuntimeException error) {
                runOnUiThread(() -> toast(R.string.problem_queue));
            }
        });
    }

    void toast(int string) {
        Toast.makeText(this, string, Toast.LENGTH_LONG).show();
    }
}
