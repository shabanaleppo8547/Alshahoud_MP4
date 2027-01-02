package org.lecturecompressor;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

import org.lecturecompressor.engine.Control;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** Hosts the pages: three tabs at the bottom and a stack of pages opened from them. */
public final class MainActivity extends Activity {
    private static final int PICK_VIDEO = 61;
    private static final int PICK_FOLDER = 62;
    private static final int NOTIFICATIONS = 63;
    private static final int PAGE_WIDTH = 640;

    enum Tab {
        NEW(R.string.tab_new), QUEUE(R.string.tab_queue), HISTORY(R.string.tab_history);
        final int label;
        Tab(int label) { this.label = label; }
    }

    interface DiskAction { void run() throws IOException; }

    Ink ink;
    QueueStore queue;
    Thumbnails thumbnails;
    /** The videos being prepared, or null. */
    Session session;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService disk = Executors.newSingleThreadExecutor();
    /** Samples and pictures for comparing; may take long, so it never holds up the queue file. */
    private final ExecutorService media = Executors.newSingleThreadExecutor();
    /** Pages on top of the tab; the last one is visible. */
    private final Deque<Screen> stack = new ArrayDeque<>();
    private Tab tab = Tab.NEW;
    private Screen root;
    private Screen visible;
    private ScrollView scroll;
    private LinearLayout content;
    private LinearLayout footer;
    private boolean pickSoundOnly;
    private OnBackInvokedCallback back;

    @Override protected void attachBaseContext(Context base) {
        super.attachBaseContext(UiLocale.context(base));
    }

    /** What outlives a rotation or a change of theme or language. */
    private record Retained(Session session, boolean preparing, boolean settings) {}

    @Override protected void onCreate(Bundle saved) {
        setTheme(Ink.dark(this) ? R.style.AppThemeDark : R.style.AppTheme);
        super.onCreate(saved);
        if (Build.VERSION.SDK_INT >= 30) getWindow().setDecorFitsSystemWindows(false);
        ink = new Ink(this);
        queue = ((LectureApplication) getApplication()).queue;
        thumbnails = new Thumbnails(this);
        if (saved != null) {
            tab = Tab.valueOf(saved.getString("tab", Tab.NEW.name()));
            pickSoundOnly = saved.getBoolean("sound");
        }
        if (getIntent().getBooleanExtra("open_queue", false)) {
            tab = Tab.QUEUE;
            getIntent().removeExtra("open_queue");
        }
        root = tabScreen(tab);
        if (getLastNonConfigurationInstance() instanceof Retained kept) {
            session = kept.session();
            if (session != null) listen(session);
            if (kept.preparing()) stack.addLast(new SetupScreen(this));
            if (kept.settings()) stack.addLast(new SettingsScreen(this));
        }
        show();
    }

    @Override public Object onRetainNonConfigurationInstance() {
        var kept = new Retained(session, stack.stream().anyMatch(page -> page instanceof SetupScreen),
                stack.stream().anyMatch(page -> page instanceof SettingsScreen));
        session = null;
        return kept;
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (intent.getBooleanExtra("open_queue", false)) select(Tab.QUEUE);
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        out.putString("tab", tab.name());
        out.putBoolean("sound", pickSoundOnly);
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

    @Override protected void onStop() {
        visible.hidden();
        super.onStop();
    }

    @Override protected void onRestart() {
        super.onRestart();
        refresh(visible);
    }

    @Override protected void onDestroy() {
        if (session != null) session.estimator.close();
        thumbnails.close();
        disk.shutdown();
        media.shutdown();
        super.onDestroy();
    }

    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            visible.tick();
            handler.postDelayed(this, 700);
        }
    };

    // Moving between pages

    private Screen tabScreen(Tab value) {
        return switch (value) {
            case NEW -> new HomeScreen(this);
            case QUEUE -> new QueueScreen(this);
            case HISTORY -> new HistoryScreen(this);
        };
    }

    void select(Tab value) {
        clearStack();
        tab = value;
        root = tabScreen(value);
        show();
    }

    void push(Screen page) {
        stack.addLast(page);
        show();
    }

    void pop() {
        if (stack.isEmpty()) return;
        var gone = stack.removeLast();
        show();
        if (gone instanceof SetupScreen) endSession();
    }

    private void clearStack() {
        stack.clear();
        endSession();
    }

    private void endSession() {
        if (session == null) return;
        session.estimator.close();
        session = null;
        run(() -> Grants.releaseUnused(this, queue.jobs()));
    }

    private boolean atStart() { return stack.isEmpty() && tab == Tab.NEW; }

    private void goBack() {
        if (!stack.isEmpty()) pop();
        else select(Tab.NEW);
    }

    /** Android 13 and later animate leaving the app, so the callback exists only when there is a way back. */
    private void updateBack() {
        if (Build.VERSION.SDK_INT < 33) return;
        var dispatcher = getOnBackInvokedDispatcher();
        if (atStart() && back != null) {
            dispatcher.unregisterOnBackInvokedCallback(back);
            back = null;
        } else if (!atStart() && back == null) {
            back = this::goBack;
            dispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, back);
        }
    }

    @Override public void onBackPressed() {
        if (atStart()) super.onBackPressed();
        else goBack();
    }

    // Drawing

    /** Rebuilds the content of the page if it is the visible one; scroll position and focus stay. */
    void refresh(Screen page) {
        if (page != visible || isDestroyed()) return;
        int[] focus = FocusPath.find(content);
        content.removeAllViews();
        fill(page);
        FocusPath.restore(content, focus);
    }

    private void show() {
        var next = stack.isEmpty() ? root : stack.getLast();
        if (visible != null) {
            visible.scrollY = scroll.getScrollY();
            visible.hidden();
        }
        visible = next;
        updateBack();

        var frame = ink.column();
        frame.setBackgroundColor(ink.paper);
        frame.setLayoutDirection(UiLocale.arabic(this) ? View.LAYOUT_DIRECTION_RTL : View.LAYOUT_DIRECTION_LTR);
        frame.setOnApplyWindowInsetsListener(MainActivity::avoidEdges);
        frame.addView(stack.isEmpty() ? tabBar() : pageBar());
        content = ink.column();
        ink.pad(content, Ink.MARGIN, stack.isEmpty() ? 20 : 8, Ink.MARGIN, 32);
        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(new PageWidth(this, content, ink.dp(PAGE_WIDTH)));
        frame.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        footer = ink.column();
        frame.addView(footer);
        if (stack.isEmpty()) frame.addView(tabs());
        fill(next);

        setContentView(frame);
        var current = scroll;
        if (next.scrollY > 0) current.post(() -> current.scrollTo(0, next.scrollY));
    }

    private void fill(Screen page) {
        page.build(content);
        footer.removeAllViews();
        var bottom = page.footer();
        if (bottom == null) return;
        ink.rule(footer);
        var inner = ink.column();
        ink.pad(inner, Ink.MARGIN, 12, Ink.MARGIN, 12);
        inner.addView(bottom, new LinearLayout.LayoutParams(-1, -2));
        footer.addView(new PageWidth(this, inner, ink.dp(PAGE_WIDTH)));
    }

    /** From Android 11 on the app draws behind the system bars and keeps its content clear of them. */
    private static WindowInsets avoidEdges(View frame, WindowInsets insets) {
        if (Build.VERSION.SDK_INT >= 30) {
            var edges = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout()
                    | WindowInsets.Type.ime());
            frame.setPadding(edges.left, edges.top, edges.right, edges.bottom);
        }
        return insets;
    }

    private View tabBar() {
        var bar = ink.row();
        ink.pad(bar, Ink.MARGIN, 6, 12, 6);
        Ink.stretch(bar, ink.text(getText(R.string.app_name), 15, ink.soft, true));
        bar.addView(ink.iconButton(R.drawable.ic_settings, R.string.settings,
                () -> push(new SettingsScreen(this))));
        return bar;
    }

    private View pageBar() {
        var bar = ink.row();
        ink.pad(bar, 12, 6, Ink.MARGIN, 6);
        bar.addView(ink.iconButton(R.drawable.ic_back, R.string.back, this::pop));
        var title = ink.heading(visible.title());
        ink.pad(title, 8, 0, 0, 0);
        Ink.stretch(bar, title);
        return bar;
    }

    /** Words instead of icons; the marker underlines the current one. */
    private View tabs() {
        var holder = ink.column();
        ink.rule(holder);
        var row = ink.row();
        ink.pad(row, 8, 4, 8, 4);
        for (var value : Tab.values()) {
            boolean current = value == tab;
            var cell = new FrameLayout(this);
            TextView word = current ? ink.marked(getText(value.label), 16)
                    : ink.text(getText(value.label), 16, ink.soft, true);
            if (current) word.setTextColor(ink.gold());
            cell.addView(word, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
            cell.setMinimumHeight(ink.dp(52));
            cell.setSelected(current);
            ink.act(cell, () -> {
                if (value != tab) select(value);
            });
            row.addView(cell, new LinearLayout.LayoutParams(0, -2, 1));
        }
        holder.addView(row);
        return holder;
    }

    // Picking files

    void pickVideos(boolean soundOnly) {
        pickSoundOnly = soundOnly;
        launch(new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("video/*").addCategory(Intent.CATEGORY_OPENABLE)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true).putExtra(Intent.EXTRA_LOCAL_ONLY, true), PICK_VIDEO);
    }

    void pickFolder() {
        launch(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                        | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
                .putExtra(Intent.EXTRA_LOCAL_ONLY, true), PICK_FOLDER);
    }

    private void launch(Intent intent, int request) {
        try {
            startActivityForResult(intent, request);
        } catch (RuntimeException error) {
            toast(R.string.no_handler);
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (result != RESULT_OK || data == null) return;
        if (request == PICK_FOLDER) {
            folderPicked(data.getData());
            return;
        }
        if (request != PICK_VIDEO) return;
        var uris = new LinkedHashSet<Uri>();
        if (data.getData() != null) uris.add(data.getData());
        ClipData clips = data.getClipData();
        if (clips != null) {
            for (int i = 0; i < clips.getItemCount(); i++) {
                if (clips.getItemAt(i).getUri() != null) uris.add(clips.getItemAt(i).getUri());
            }
        }
        if (uris.isEmpty()) return;
        var choices = new Choices();
        choices.destination = Grants.folder(this);
        if (pickSoundOnly) choices.pick(Choices.Sound.ONLY);
        prepare(List.copyOf(uris), new Session(this, choices, ""), null);
    }

    private void folderPicked(Uri folder) {
        if (folder == null) return;
        if (!"com.android.externalstorage.documents".equals(folder.getAuthority())) {
            toast(R.string.local_folder_only);
            return;
        }
        try {
            Grants.rememberFolder(this, folder);
        } catch (SecurityException error) {
            toast(R.string.grant_failed);
            return;
        }
        if (session != null) session.choices.destination = folder.toString();
        refresh(visible);
    }

    /** Opens the settings of a queue entry that did not finish, to change and try again. */
    void edit(QueueStore.Job job) {
        prepare(List.of(Uri.parse(job.input())), new Session(this, Choices.like(job.spec()), job.id()), job.spec());
    }

    private void prepare(List<Uri> uris, Session next, JobSpec trim) {
        clearStack();
        session = next;
        listen(next);
        next.loading = uris.size();
        push(new SetupScreen(this));
        for (var uri : uris) disk.execute(() -> read(uri, next, trim));
    }

    private void listen(Session target) {
        target.changed = () -> {
            if (visible instanceof SetupScreen page && session == target) page.changed();
        };
    }

    private void read(Uri uri, Session target, JobSpec trim) {
        Draft draft = null;
        // A job being edited already has its lasting permission.
        if (OutputFiles.isLocalDocument(uri) && (trim != null || Grants.take(this, uri))) {
            try {
                var info = Engines.probe(this, uri, new Control());
                draft = new Draft(uri, info, Engines.source(this, uri, info));
                if (trim != null) draft.trimLike(trim);
            } catch (IOException | RuntimeException error) {
                Log.w("LecturePick", "Video could not be read", error);
            }
        }
        String name = draft == null ? Engines.displayName(this, uri, getString(R.string.source_name_default)) : "";
        var ready = draft;
        handler.post(() -> {
            target.loading--;
            if (ready == null) target.rejected.add(name);
            else target.drafts.add(ready);
            target.changed.run();
        });
    }

    // Starting work

    /** Puts the prepared files in the queue with whatever has been measured so far. */
    void enqueue(List<Estimator.Item> items) {
        var current = session;
        if (current == null || current.submitted) return;
        current.submitted = true;
        var jobs = new ArrayList<QueueStore.Job>();
        for (var item : items) {
            jobs.add(QueueStore.Job.create(item.draft().uri, item.draft().source, item.spec(), item.plan()));
        }
        current.estimator.want(List.of());
        disk.execute(() -> {
            try {
                queue.add(jobs);
                if (!current.replaces.isEmpty()) queue.forget(current.replaces);
                runOnUiThread(() -> {
                    if (isDestroyed()) return;
                    startQueue();
                    select(Tab.QUEUE);
                });
            } catch (IOException error) {
                runOnUiThread(() -> {
                    current.submitted = false;
                    toast(R.string.problem_queue);
                });
            }
        });
    }

    void startQueue() {
        try {
            CompressionService.start(this);
        } catch (IllegalStateException error) {
            toast(R.string.problem_system);
            return;
        }
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            // Work goes on either way; Android stops asking after two refusals.
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, NOTIFICATIONS);
        }
    }

    void forget(String id) {
        run(() -> {
            queue.forget(id);
            Grants.releaseUnused(this, queue.jobs());
        });
    }

    /** Runs a change to the queue or a file off the main thread, then redraws the page. */
    void run(DiskAction action) {
        disk.execute(() -> {
            try {
                action.run();
                runOnUiThread(() -> refresh(visible));
            } catch (IOException | RuntimeException error) {
                Log.e("LectureQueue", "Change failed", error);
                runOnUiThread(() -> toast(R.string.problem_queue));
            }
        });
    }

    /**
     * Runs slow picture work in the background and hands its result to the main thread, null after
     * a failure. Nothing is delivered once the control is cancelled.
     */
    <T> void prepareMedia(Control control, Callable<T> work, Consumer<T> done) {
        if (media.isShutdown()) return;
        media.execute(() -> {
            T value = null;
            try {
                control.check();
                value = work.call();
            } catch (Control.Cancelled cancelled) {
                return;
            } catch (Exception error) {
                Log.w("LecturePreview", "Pictures could not be prepared", error);
            }
            T result = value;
            handler.post(() -> {
                if (!control.cancelled() && !isDestroyed()) done.accept(result);
            });
        });
    }

    void open(QueueStore.Job job, boolean share) {
        Uri uri = Uri.parse(job.output().uri());
        String mime = OutputFiles.mime(OutputFiles.audioOnly(job));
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

    // Messages

    void confirm(CharSequence message, int action, Runnable confirmed) {
        new AlertDialog.Builder(this).setMessage(message).setNegativeButton(R.string.back_out, null)
                .setPositiveButton(action, (dialog, which) -> confirmed.run()).show();
    }

    void toast(int message) { Toast.makeText(this, message, Toast.LENGTH_LONG).show(); }
}
