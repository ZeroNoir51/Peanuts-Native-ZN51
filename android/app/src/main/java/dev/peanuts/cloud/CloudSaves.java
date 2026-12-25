package dev.peanuts.cloud;
// zn51: new file. Cloud saves on the device: the check before a game starts, the upload once it has closed, the conflict question, and the status line on
// the game's page. Hooks (each one line, tagged zn51): MainActivity.startWithDriver (beforeStart), MainActivity.onResume (onHome), GamePage's panel and
// phone top (line), LibrarySettings.add (CloudSettings.row).

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.widget.TextView;

import java.io.File;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import dev.nxnative.android.CloudSaveFind;
import dev.nxnative.android.CloudSaveStore;
import dev.nxnative.android.R;
import dev.peanuts.ui.PUi;
import dev.peanuts.ui.Popups;
import dev.peanuts.ui.Sheet;

/**
 * <ul>
 * <li><b>Before a start</b> ({@link #beforeStart}): the game's save and the server's are compared (CloudSync.decide) while a sheet says so; the side that
 *     changed alone goes to the other, a conflict is asked, and the game then starts. A server that does not answer (8 s at most) never stops the game: it
 *     starts on this device's save, which goes up once it has closed.</li>
 * <li><b>After</b> ({@link #onHome}, at every return to Home and each minute while a game waits): a game played since its last check is uploaded once its
 *     save's lock is free (its process has ended); a server whose save changed meanwhile is a conflict, never overwritten.</li>
 * <li><b>The status line</b> ({@link #line}) under the game's name: synced (when), not synced (why), or off.</li>
 * </ul>
 * One worker thread: two syncs of a game never meet.
 */
public final class CloudSaves {
    private CloudSaves() {}

    private static final ExecutorService WORK = Executors.newSingleThreadExecutor(r -> new Thread(r, "zn51-cloud"));
    private static final Handler UI = new Handler(Looper.getMainLooper());
    /** What a game's sync does right now ("Checking", "Uploading", "Downloading") */
    private static final Map<String, String> busy = new ConcurrentHashMap<>();
    /** One start that passes the check: the start beforeStart runs after its check */
    private static final Set<String> passing = new HashSet<>();
    private static final Map<TextView, String> lines = new WeakHashMap<>();
    private static boolean retrying;

    static String id(String titleId) { return titleId.toUpperCase(Locale.ROOT); }

    // ---- before a start

    /** true: the check runs and starts the game itself (go) when it is done; false: the caller starts it now (cloud saves off, or this is that start) */
    public static boolean beforeStart(Activity a, String titleId, Runnable go) {
        String id = id(titleId);
        synchronized (passing) { if (passing.remove(id)) return false; }
        if (!CloudPrefs.ready(a)) return false;
        Runnable start = () -> {
            synchronized (passing) { passing.add(id); }
            CloudPrefs.pending(a, id, true);   // played: checked again once the game has closed
            changed(id);
            go.run();
        };
        sync(a, id, start, true);
        return true;
    }

    /** Settings and the status line's Sync now: the same check, with nothing started after it */
    public static void syncNow(Activity a, String titleId) {
        String id = id(titleId);
        if (!CloudPrefs.ready(a)) { CloudSettings.open(a); return; }
        CloudSaveStore.Files f = CloudSaveFind.of(a, id);
        if (f != null && f.inUse()) { Popups.warning(a, "The game is running: its save syncs once it has closed.", "cloud"); return; }
        sync(a, id, () -> changed(id), false);
    }

    /** start: run after the sync whatever happened (beforeStart), or only refreshes (syncNow) */
    private static void sync(Activity a, String id, Runnable after, boolean starting) {
        if (busy.containsKey(id)) { if (starting) after.run(); return; }
        java.util.concurrent.atomic.AtomicBoolean done = new java.util.concurrent.atomic.AtomicBoolean();   // the game started (or the sync ended): set once
        Runnable finish = () -> { if (done.compareAndSet(false, true)) after.run(); };
        AlertDialog[] wait = {null};
        Sheet s = new Sheet(a).setTitle("Cloud save").setMessage("Checking the cloud save on " + CloudPrefs.host(a) + "…");
        if (starting) s.setNegativeButton("Play without syncing", (d, w) -> finish.run());
        else s.setNegativeButton("Close", null);
        s.setCancelable(false);
        wait[0] = s.show();
        Context app = a.getApplicationContext();
        busy.put(id, "Checking");
        changed(id);
        WORK.execute(() -> {
            String msg = null; boolean ok = true;
            CloudSync.Plan plan = null;
            CloudSaveStore.Files f = CloudSaveFind.of(app, id);
            try (SftpRemote r = open(app)) {
                if (f == null) throw new IOException("this game has no card in the library");
                Local l = new Local(f, app);
                plan = CloudSync.plan(r, id, l, CloudPrefs.last(app, id));
                switch (plan.action) {
                    case NOTHING:
                        if (plan.local != null) CloudPrefs.synced(app, id, plan.local, "same");
                        break;
                    case FIRST_UPLOAD:
                    case UPLOAD:
                        if (done.get()) throw new IOException("skipped: the game was started without waiting");   // its save's lock is the game's now
                        busy.put(id, "Uploading"); changed(id);
                        CloudSync.State up = CloudSync.upload(r, id, l, plan.cloud == null ? null : plan.cloud.hash, device(app), version(), work(app, id));
                        CloudPrefs.synced(app, id, up.hash, "up");
                        msg = "Cloud save updated with this device's save.";
                        break;
                    case DOWNLOAD:
                        if (done.get()) throw new IOException("skipped: the game was started without waiting");
                        busy.put(id, "Downloading"); changed(id);
                        CloudSync.download(r, id, plan.cloud, l, work(app, id));
                        CloudPrefs.synced(app, id, plan.cloud.hash, "down");
                        msg = "Save downloaded from the cloud (" + plan.cloud.device + ", " + when(plan.cloud.time) + ").";
                        break;
                    case CONFLICT:
                        CloudPrefs.conflict(app, id, true);
                        break;
                }
            } catch (SftpRemote.UnknownHost e) {
                ok = false;
                CloudPrefs.error(app, id, e.changed ? "the server's key changed: check it in Settings › Cloud saves" : "the server is not accepted yet");
                msg = e.changed ? "The server's identity changed, so the save was not synced. Check it in Settings › Cloud saves." : "Accept the server in Settings › Cloud saves first.";
            } catch (IOException | RuntimeException e) {
                ok = false;
                CloudPrefs.error(app, id, short_(e));
                msg = "Cloud save not synced: " + short_(e) + (starting ? ". The game plays this device's save, which goes up after." : "");
            }
            final CloudSync.Plan p = plan; final String m = msg; final boolean good = ok;
            UI.post(() -> {
                busy.remove(id);
                changed(id);
                if (wait[0] != null && wait[0].isShowing()) try { wait[0].dismiss(); } catch (RuntimeException ignored) { }
                if (done.get()) return;   // the player played without waiting
                if (good && p != null && p.action == CloudSync.Action.CONFLICT) { conflict(a, id, p, f, finish, starting); return; }
                if (m != null && !a.isFinishing()) { if (good) Popups.success(a, m, "cloud"); else Popups.warning(a, m, "cloud"); }
                finish.run();
            });
        });
    }

    /** Both sides changed: the two saves' times, and the player picks one; the other stays in the server's history or this device's backups */
    private static void conflict(Activity a, String id, CloudSync.Plan p, CloudSaveStore.Files f, Runnable finish, boolean starting) {
        if (a.isFinishing()) { finish.run(); return; }
        long here = f == null ? 0 : f.time();
        String msg = "The save on this device and the one in the cloud were both played since they last matched.\n\n"
                + "This device: last saved " + when(here) + "\n"
                + "Cloud: " + when(p.cloud.time) + ", from " + (p.cloud.device.isEmpty() ? "another device" : p.cloud.device) + "\n\n"
                + "Choose the one to keep. Using the cloud's backs this device's save up first (Saves › Restore saves); keeping this device's leaves the cloud's in the server's history.";
        Sheet s = new Sheet(a).setTitle("Which save do you keep?").setMessage(msg)
                .setPositiveButton("Use the cloud's", (d, w) -> resolve(a, id, p, false, finish))
                .setNeutralButton("Keep this device's", (d, w) -> resolve(a, id, p, true, finish))
                .setNegativeButton(starting ? "Don't play" : "Decide later", (d, w) -> changed(id));
        s.setCancelable(false);
        s.show();
    }

    private static void resolve(Activity a, String id, CloudSync.Plan p, boolean keepHere, Runnable finish) {
        Context app = a.getApplicationContext();
        AlertDialog wait = new Sheet(a).setTitle("Cloud save").setMessage(keepHere ? "Uploading this device's save…" : "Downloading the cloud's save…").setCancelable(false).show();
        busy.put(id, keepHere ? "Uploading" : "Downloading");
        changed(id);
        WORK.execute(() -> {
            String err = null;
            try (SftpRemote r = open(app)) {
                CloudSaveStore.Files f = CloudSaveFind.of(app, id);
                if (f == null) throw new IOException("this game has no card in the library");
                Local l = new Local(f, app);
                if (keepHere) {
                    CloudSync.State up = CloudSync.upload(r, id, l, p.cloud.hash, device(app), version(), work(app, id));
                    CloudPrefs.synced(app, id, up.hash, "up");
                } else {
                    CloudSync.download(r, id, p.cloud, l, work(app, id));
                    CloudPrefs.synced(app, id, p.cloud.hash, "down");
                }
            } catch (IOException | RuntimeException e) {
                err = short_(e);
                CloudPrefs.error(app, id, err);
            }
            final String why = err;
            UI.post(() -> {
                busy.remove(id);
                changed(id);
                try { wait.dismiss(); } catch (RuntimeException ignored) { }
                if (why != null) {
                    if (!a.isFinishing()) new Sheet(a).setTitle("Cloud save not synced").setMessage(why + "\n\nNothing was changed on this device.")
                            .setPositiveButton("OK", null).show();
                    return;   // nothing started: the player sees why first
                }
                if (!a.isFinishing()) Popups.success(a, keepHere ? "This device's save is now the cloud's." : "The cloud's save is now this device's.", "cloud");
                finish.run();
            });
        });
    }

    // ---- after a game

    /** Home again: the games played since their last check upload once their game has closed; a game still running is looked at again in a minute */
    public static void onHome(Activity a) {
        if (!CloudPrefs.ready(a)) return;
        Context app = a.getApplicationContext();
        boolean waiting = false;
        for (String id : CloudPrefs.pending(app)) {
            if (busy.containsKey(id) || CloudPrefs.conflict(app, id)) continue;
            CloudSaveStore.Files f = CloudSaveFind.of(app, id);
            if (f == null) { CloudPrefs.pending(app, id, false); continue; }
            if (f.inUse()) { waiting = true; continue; }
            busy.put(id, "Uploading");
            changed(id);
            WORK.execute(() -> upload(app, id, f));
        }
        if ((waiting || !CloudPrefs.pending(app).isEmpty()) && !retrying) {
            retrying = true;
            WeakReference<Activity> w = new WeakReference<>(a);
            UI.postDelayed(() -> { retrying = false; Activity x = w.get(); if (x != null && !x.isFinishing()) onHome(x); }, 60_000);
        }
    }

    private static void upload(Context app, String id, CloudSaveStore.Files f) {
        try {
            String h = f.hash(), last = CloudPrefs.last(app, id);
            if (h == null || h.equals(last)) { CloudPrefs.pending(app, id, false); CloudPrefs.error(app, id, null); return; }
            try (SftpRemote r = open(app)) {
                CloudSync.State c = CloudSync.cloud(r, id);
                if (c != null && c.hash.equals(h)) CloudPrefs.synced(app, id, h, "same");
                else if (c == null || c.hash.equals(last)) {
                    CloudSync.State up = CloudSync.upload(r, id, new Local(f, app), c == null ? null : c.hash, device(app), version(), work(app, id));
                    CloudPrefs.synced(app, id, up.hash, "up");
                } else {
                    CloudPrefs.conflict(app, id, true);   // another device uploaded since: asked at the next start, or with Sync now
                    return;
                }
                CloudPrefs.pending(app, id, false);
            }
        } catch (IOException | RuntimeException e) {
            CloudPrefs.error(app, id, short_(e));   // pending stays: tried again
        } finally {
            busy.remove(id);
            changed(id);
        }
    }

    // ---- the status line

    /** "Cloud save: synced · today 14:02", or not synced and why; a tap shows the details with Sync now */
    public static View line(Activity a, String titleId) {
        String id = id(titleId);
        TextView t = PUi.small(a, "");
        t.setMaxLines(3);
        t.setFocusable(true);
        t.setClickable(true);
        t.setBackground(PUi.round(0, PUi.dp(a, 8), 0, 0));
        t.setPadding(0, PUi.dp(a, 2), 0, PUi.dp(a, 2));
        t.setOnClickListener(v -> details(a, id));
        lines.put(t, id);
        paint(t, id, null);
        if (CloudPrefs.ready(a) && !busy.containsKey(id)) {   // whether this device's save changed since the last sync: read off the main thread
            Context app = a.getApplicationContext();
            WORK.execute(() -> {
                String h = null;
                try { CloudSaveStore.Files f = CloudSaveFind.of(app, id); h = f == null ? null : f.hash(); } catch (IOException | RuntimeException ignored) { }
                final String local = h;
                UI.post(() -> paint(t, id, local));
            });
        }
        return t;
    }

    /** local: this device's save hash when it was just read, else null */
    private static void paint(TextView t, String id, String local) {
        Context c = t.getContext();
        String text; boolean good = false;
        String last = CloudPrefs.last(c, id), err = CloudPrefs.error(c, id), doing = busy.get(id);
        boolean changedHere = local != null && !local.equals(last);
        if (!CloudPrefs.on(c)) text = "☁ Cloud save: off";
        else if (CloudPrefs.refused(c)) text = "☁ Not synced: the server refused the login. Check it in Settings › Cloud saves";
        else if (!CloudPrefs.ready(c)) text = "☁ Cloud save: not set up (Settings › Cloud saves)";
        else if (doing != null) text = "☁ Cloud save: " + doing.toLowerCase(Locale.ROOT) + "…";
        else if (CloudPrefs.conflict(c, id)) text = "☁ Not synced: this device and the cloud both changed. Tap to choose";
        else if (CloudPrefs.pending(c, id) && err != null) text = "☁ Not synced: " + err + ". Tries again";
        else if (CloudPrefs.pending(c, id)) text = "☁ Not synced: uploads when the game closes";
        else if (changedHere) text = "☁ Not synced: changed on this device. Tap to sync";
        else if (last == null) text = err != null ? "☁ Not synced: " + err : "☁ Not synced yet: syncs at the next start";
        else { text = "☁ Synced · " + when(CloudPrefs.lastTime(c, id)); good = true; }
        t.setText(text);
        t.setTextColor(PUi.col(c, good ? R.color.bn_leaf : CloudPrefs.on(c) ? R.color.bn_danger : R.color.bn_text_2));
        t.setContentDescription(text.replace("☁ ", ""));
    }

    /** Repaints every status line of the game (any thread) */
    static void changed(String id) {
        UI.post(() -> {
            for (Map.Entry<TextView, String> e : new ArrayList<>(lines.entrySet())) if (e.getValue().equals(id) && e.getKey().isAttachedToWindow()) paint(e.getKey(), id, null);
        });
    }

    private static void details(Activity a, String id) {
        if (!CloudPrefs.ready(a)) { CloudSettings.open(a); return; }
        StringBuilder s = new StringBuilder();
        s.append("Server: ").append(CloudPrefs.user(a)).append('@').append(CloudPrefs.host(a)).append(", folder ").append(CloudPrefs.folder(a)).append("/saves/").append(id).append("\n\n");
        long t = CloudPrefs.lastTime(a, id);
        String way = CloudPrefs.lastWay(a, id);
        s.append("Last sync: ").append(t == 0 ? "never" : when(t) + ("up".equals(way) ? " (uploaded)" : "down".equals(way) ? " (downloaded)" : " (already the same)")).append('\n');
        String err = CloudPrefs.error(a, id);
        if (err != null) s.append("Last problem: ").append(err).append('\n');
        if (CloudPrefs.pending(a, id)) s.append("Played since: uploads once the game has closed.\n");
        s.append("\nThe save is checked before each start of the game from this app and uploaded after it closes. The server keeps the last ").append(CloudSync.KEEP).append(" saves.");
        new Sheet(a).setTitle("Cloud save · " + CloudSaveFind.name(a, id)).setMessage(s)
                .setPositiveButton("Sync now", (d, w) -> syncNow(a, id))
                .setNeutralButton("Settings", (d, w) -> CloudSettings.open(a))
                .setNegativeButton("Close", null).show();
    }

    // ---- shared

    static SftpRemote open(Context c) throws IOException {
        try { return connect(c); }
        catch (SftpRemote.Refused e) { CloudPrefs.refused(c, true); throw e; }
    }

    private static SftpRemote connect(Context c) throws IOException {
        if (CloudPrefs.usesKey(c)) return SftpRemote.open(CloudPrefs.host(c), CloudPrefs.port(c), CloudPrefs.user(c), CloudKey.identity(c), null, CloudPrefs.hostKey(c), CloudPrefs.folder(c));
        String pw = CloudPrefs.password(c);
        if (pw == null) throw new IOException("no password is saved: type it in Settings › Cloud saves");
        return SftpRemote.open(CloudPrefs.host(c), CloudPrefs.port(c), CloudPrefs.user(c), null, pw, CloudPrefs.hostKey(c), CloudPrefs.folder(c));
    }

    static File work(Context c, String id) { return new File(c.getCacheDir(), "cloud/" + id); }

    static String device(Context c) {
        String n = null;
        try { n = Settings.Global.getString(c.getContentResolver(), "device_name"); } catch (RuntimeException ignored) { }
        if (n == null || n.trim().isEmpty()) n = (Build.MANUFACTURER == null ? "" : Build.MANUFACTURER + " ") + Build.MODEL;
        return n.trim();
    }

    static String version() { return dev.nxnative.android.BuildConfig.VERSION_NAME; }

    static String when(long t) {
        if (t <= 0) return "unknown";
        Date d = new Date(t);
        long days = (System.currentTimeMillis() - t) / 86_400_000L;
        String time = DateFormat.getTimeInstance(DateFormat.SHORT).format(d);
        if (android.text.format.DateUtils.isToday(t)) return "today " + time;
        if (days < 2 && android.text.format.DateUtils.isToday(t + 86_400_000L)) return "yesterday " + time;
        return DateFormat.getDateInstance(DateFormat.MEDIUM).format(d) + " " + time;
    }

    static String short_(Throwable e) {
        String m = e.getMessage();
        if (m == null || m.isEmpty()) m = e.getClass().getSimpleName();
        return m.length() > 160 ? m.substring(0, 157) + "…" : m;
    }

    /** The device's save as CloudSync sees it */
    static final class Local implements CloudSync.Local {
        final CloudSaveStore.Files f;
        final File work;
        Local(CloudSaveStore.Files f, Context c) { this.f = f; this.work = new File(c.getCacheDir(), "cloud-work"); }
        @Override public String hash() throws IOException { return f.hash(); }
        @Override public long time() { return f.time(); }
        @Override public void pack(File zip) throws IOException { f.pack(new File(work, "pack"), zip); }
        @Override public void restore(File zip) throws IOException { f.restore(zip, new File(work, "restore")); }
    }

}
