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
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import dev.peanuts.app.CloudSaveFind;
import dev.peanuts.app.CloudSaveStore;
import dev.peanuts.app.R;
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
    private static final Map<TextView, String> playedLines = new WeakHashMap<>();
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
        if (busy.containsKey(id) && !starting) return;   // a start waits for it instead: the work runs one job at a time, so its check comes right after
        java.util.concurrent.atomic.AtomicBoolean done = new java.util.concurrent.atomic.AtomicBoolean();   // the game started (or the sync ended): set once
        Runnable finish = () -> { if (done.compareAndSet(false, true)) after.run(); };
        AlertDialog[] wait = {null};
        Sheet s = new Sheet(a).setTitle("Cloud save").setMessage("Checking the cloud save on " + CloudPrefs.host(a) + "…");
        boolean writing = starting && busy.containsKey(id);   // the page's sync may be writing the save right now: no playing over it
        if (writing) s.setMessage("Finishing the cloud sync this page started…").setNegativeButton("Don't play", null);
        else if (starting) s.setNegativeButton("Play without syncing", (d, w) -> finish.run());
        else s.setNegativeButton("Close", null);
        s.setCancelable(false);
        Runnable showWait = () -> { if (!done.get() && busy.containsKey(id) && !a.isFinishing()) wait[0] = s.show(); };
        UI.postDelayed(showWait, starting ? WAIT_SHOWN_AFTER : 0);   // a start whose save is already in step goes straight in
        Context app = a.getApplicationContext();
        busy.put(id, "Checking");
        changed(id);
        WORK.execute(() -> {
            String msg = null; boolean ok = true;
            CloudSync.Plan plan = null;
            CloudSaveStore.Files f = CloudSaveFind.of(app, id);
            try (SftpRemote r = open(app)) {
                if (f == null) throw new IOException("this game has no card in the library");
                Local l = new Local(f, app, id);
                plan = CloudSync.plan(r, id, l, CloudPrefs.last(app, id));
                CloudPrefs.cloud(app, id, plan.cloud);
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
                        CloudPrefs.cloud(app, id, up);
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
                playTime(r, app, id);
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
                UI.removeCallbacks(showWait);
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
                Local l = new Local(f, app, id);
                if (keepHere) {
                    CloudSync.State up = CloudSync.upload(r, id, l, p.cloud.hash, device(app), version(), work(app, id));
                    CloudPrefs.synced(app, id, up.hash, "up");
                    CloudPrefs.cloud(app, id, up);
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
            CloudSync.LiveLog log = CloudPrefs.live(app, id);
            if (h == null || h.equals(last) && !log.any()) {   // played without saving: only the play time is new
                CloudPrefs.pending(app, id, false); CloudPrefs.error(app, id, null);
                try (SftpRemote r = open(app)) { playTime(r, app, id); }
                catch (IOException | RuntimeException e) { android.util.Log.w("peanuts", "cloud play time of " + id + ": " + short_(e)); }   // the next check brings it
                return;
            }
            try (SftpRemote r = open(app)) {
                playTime(r, app, id);
                CloudSync.State c = CloudSync.cloud(r, id);
                CloudPrefs.cloud(app, id, c);
                CloudSync.Action what = CloudSync.decide(h, c, last, log);   // the saves sent while it ran (CloudLive) are this device's own
                if (what == CloudSync.Action.NOTHING) CloudPrefs.synced(app, id, h, "same");
                else if (what == CloudSync.Action.UPLOAD || what == CloudSync.Action.FIRST_UPLOAD) {
                    CloudSync.State up = CloudSync.upload(r, id, new Local(f, app, id), c == null ? null : c.hash, device(app), version(), work(app, id));
                    CloudPrefs.synced(app, id, up.hash, "up");
                    CloudPrefs.cloud(app, id, up);
                } else if (what == CloudSync.Action.CONFLICT) {
                    CloudPrefs.conflict(app, id, true);   // another device uploaded since: asked at the next start, or with Sync now
                    return;
                }   // DOWNLOAD: another device played on from the save this one sent while playing: it comes down when the game's page opens or at Play
                CloudPrefs.pending(app, id, false);
            }
        } catch (IOException | RuntimeException e) {
            CloudPrefs.error(app, id, short_(e));   // pending stays: tried again
        } finally {
            busy.remove(id);
            changed(id);
        }
    }

    // ---- the total play time

    /** With each sync of a game's save, whatever became of the save: its total play time is the greater of this device's and the server's (CloudSync.playTime). A failure is only logged */
    private static void playTime(SftpRemote r, Context app, String id) {
        try {
            CloudSync.playTime(r, id, new CloudSync.Played() {
                @Override public long ms() { dev.peanuts.launch.PlayLedger.Entry e = dev.peanuts.launch.PlayTime.of(app, id); return e == null ? 0 : e.ms; }
                @Override public void raise(long ms) throws IOException { dev.peanuts.launch.PlayTime.raise(app, id, ms); }
            }, device(app));
        } catch (IOException | RuntimeException e) { android.util.Log.w("peanuts", "cloud play time of " + id + ": " + short_(e)); }
    }

    /** The game page's Played line t, painted again after a sync; hidden while the game was never played */
    public static TextView played(TextView t, String titleId) {
        playedLines.put(t, id(titleId));
        t.setVisibility(t.length() == 0 ? View.GONE : View.VISIBLE);
        return t;
    }

    private static void paintPlayed(TextView t, String id) {
        CharSequence s = dev.peanuts.launch.PlayTime.line(t.getContext(), id);
        if (s == null) return;
        t.setText(s);
        t.setVisibility(View.VISIBLE);
    }

    // ---- the status line

    /** "Cloud save: synced, today 14:02", or not synced and why; a tap shows the details with Sync now */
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
        if (CloudPrefs.ready(a) && !busy.containsKey(id)) {   // whether this device's save changed since the last sync, and who played last: off the main thread
            Context app = a.getApplicationContext();
            WORK.execute(() -> {
                String h = null;
                try { CloudSaveStore.Files f = CloudSaveFind.of(app, id); h = f == null ? null : f.hash(); } catch (IOException | RuntimeException ignored) { }
                final String local = h;
                UI.post(() -> paint(t, id, local));
                if (System.currentTimeMillis() - CloudPrefs.cloudRead(app, id) < PEEK_EVERY) return;
                quiet(app, id);   // its end repaints the line (changed), with the save as it is now
            });
        }
        return t;
    }

    /** A start's "Checking…" sheet waits this long: a check that finds nothing to do is over before it shows */
    static final long WAIT_SHOWN_AFTER = 700;

    /**
     * The game's page opened: the same check as before a start, without asking anything (on the worker thread). Only one side changed: copied to the
     * other (a download backs this device's save up first, as always). Both changed: marked, and asked at the tap on the status line or at Play. A game
     * running, or no network: nothing is done, and the start checks again anyway.
     */
    static void quiet(Context app, String id) {
        if (busy.containsKey(id) || CloudPrefs.conflict(app, id)) return;
        CloudSaveStore.Files f = CloudSaveFind.of(app, id);
        if (f == null || f.inUse()) return;
        busy.put(id, "Checking");
        changed(id);
        try (SftpRemote r = open(app)) {
            Local l = new Local(f, app, id);
            CloudSync.Plan p = CloudSync.plan(r, id, l, CloudPrefs.last(app, id));
            CloudPrefs.cloud(app, id, p.cloud);
            switch (p.action) {
                case NOTHING:
                    if (p.local != null) CloudPrefs.synced(app, id, p.local, "same");
                    break;
                case FIRST_UPLOAD:
                case UPLOAD: {
                    busy.put(id, "Uploading"); changed(id);
                    CloudSync.State s = CloudSync.upload(r, id, l, p.cloud == null ? null : p.cloud.hash, device(app), version(), work(app, id));
                    CloudPrefs.synced(app, id, s.hash, "up");
                    CloudPrefs.cloud(app, id, s);
                    CloudPrefs.pending(app, id, false);
                    break;
                }
                case DOWNLOAD:
                    busy.put(id, "Downloading"); changed(id);
                    CloudSync.download(r, id, p.cloud, l, work(app, id));
                    CloudPrefs.synced(app, id, p.cloud.hash, "down");
                    break;
                case CONFLICT:
                    CloudPrefs.conflict(app, id, true);
                    break;
            }
            playTime(r, app, id);
        } catch (SftpRemote.UnknownHost e) {
            CloudPrefs.error(app, id, e.changed ? "the server's key changed: check it in Settings › Cloud saves" : "the server is not accepted yet");
        } catch (IOException | RuntimeException e) {
            CloudPrefs.error(app, id, short_(e));
        } finally {
            busy.remove(id);
            changed(id);
        }
    }

    /** How often a game's page syncs on its own (once per opening at most) */
    static final long PEEK_EVERY = 2 * 60_000L;

    /** "Last played on Thor, today 14:02": the device that uploaded the cloud's save, when it is not this one */
    static String lastOn(Context c, String id) {
        String d = CloudPrefs.cloudDevice(c, id);
        long t = CloudPrefs.cloudTime(c, id);
        if (d.isEmpty() || t == 0 || d.equals(device(c))) return null;
        return "Last played on " + d + ", " + ago(t);
    }

    /** "2 h ago", "5 min ago", "yesterday 21:40", or the date */
    static String ago(long t) {
        long d = System.currentTimeMillis() - t;
        if (d < 0) return when(t);
        if (d < 60_000) return "just now";
        if (d < 3_600_000) return (d / 60_000) + " min ago";
        if (d < 12 * 3_600_000L) return (d / 3_600_000) + " h ago";
        return when(t);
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
        else { text = "☁ Synced, " + when(CloudPrefs.lastTime(c, id)); good = true; }
        String on = CloudPrefs.ready(c) ? lastOn(c, id) : null;
        if (on != null) text += "\n" + on;
        t.setText(text);
        t.setTextColor(PUi.col(c, good ? R.color.pn_leaf : CloudPrefs.on(c) ? R.color.pn_danger : R.color.pn_text_2));
        t.setContentDescription(text.replace("☁ ", ""));
    }

    /** Repaints every status line of the game (any thread) */
    static void changed(String id) {
        UI.post(() -> {
            for (Map.Entry<TextView, String> e : new ArrayList<>(lines.entrySet())) if (e.getValue().equals(id) && e.getKey().isAttachedToWindow()) paint(e.getKey(), id, null);
            for (Map.Entry<TextView, String> e : new ArrayList<>(playedLines.entrySet())) if (e.getValue().equals(id) && e.getKey().isAttachedToWindow()) paintPlayed(e.getKey(), id);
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
        String on = lastOn(a, id);
        if (on != null) s.append(on).append('\n');
        s.append("\nThe save is checked before each start of the game from this app and uploaded after it closes. With the Save timeline on (the quick menu's Peanuts tab), each save the game makes also goes up while you play, as the cloud's newest only: it takes no kept save's place. The total play time goes along: every device gets the greatest. ").append(CloudSync.KEPT);
        new Sheet(a).setTitle("Cloud save: " + CloudSaveFind.name(a, id)).setMessage(s)
                .setPositiveButton("Sync now", (d, w) -> syncNow(a, id))
                .setNeutralButton("Older saves", (d, w) -> versions(a, id))
                .setNegativeButton("Close", null).show();
    }

    // ---- older saves

    /** The saves the server keeps for the game, newest first, with when and which device; one tapped is restored here and becomes the cloud's newest */
    static void versions(Activity a, String id) {
        Context app = a.getApplicationContext();
        AlertDialog wait = new Sheet(a).setTitle("Older saves").setMessage("Reading the server's saves…").setCancelable(true).show();
        WORK.execute(() -> {
            List<CloudSync.Version> vs = null; CloudSync.State cur = null; String err = null;
            try (SftpRemote r = open(app)) { cur = CloudSync.cloud(r, id); vs = CloudSync.versions(r, id); CloudPrefs.cloud(app, id, cur); }
            catch (IOException | RuntimeException e) { err = short_(e); }
            final List<CloudSync.Version> list = vs; final CloudSync.State now = cur; final String why = err;
            UI.post(() -> {
                if (!wait.isShowing()) return;   // closed meanwhile
                try { wait.dismiss(); } catch (RuntimeException ignored) { }
                if (a.isFinishing()) return;
                if (why != null) { Popups.warning(a, "Could not read the older saves: " + why, "cloud"); return; }
                if (list.isEmpty()) { new Sheet(a).setTitle("Older saves").setMessage("The server has no save of this game yet.").setPositiveButton("OK", null).show(); return; }
                String here = CloudPrefs.last(app, id);
                CharSequence[] rows = new CharSequence[list.size()];
                for (int i = 0; i < rows.length; i++) {
                    CloudSync.Version v = list.get(i);
                    StringBuilder s = new StringBuilder(when(v.time)).append(", ").append(v.device.isEmpty() ? "unknown device" : v.device);
                    if (now != null && v.zip.equals(now.zip)) s.append(v.live ? ", the cloud's now, sent while playing" : ", the cloud's now");
                    else if (!v.hash.isEmpty() && v.hash.equals(here)) s.append(", this device's");
                    if (v.bytes > 0) s.append(", ").append(Math.max(1, v.bytes / 1024)).append(" KB");
                    rows[i] = s;
                }
                new Sheet(a).setTitle("Older saves: " + CloudSaveFind.name(a, id))
                        .setItems(rows, (d, i) -> restoreAsk(a, id, list.get(i), now))
                        .setNegativeButton("Close", null).show();
            });
        });
    }

    private static void restoreAsk(Activity a, String id, CloudSync.Version v, CloudSync.State now) {
        if (now != null && v.zip.equals(now.zip) && v.hash.equals(CloudPrefs.last(a, id))) {
            Popups.success(a, "That is already the save on this device and in the cloud.", "cloud");
            return;
        }
        new Sheet(a).setTitle("Restore this save?")
                .setMessage("The save from " + when(v.time) + (v.device.isEmpty() ? "" : " (" + v.device + ")") + " comes back on this device and becomes the cloud's newest, "
                        + "so your other devices get it at their next start.\n\nThis device's save now is backed up first (Saves › Restore saves), and the cloud's now stays in this list.")
                .setPositiveButton("Restore", (d, w) -> restore(a, id, v, now))
                .setNegativeButton("Cancel", null).show();
    }

    private static void restore(Activity a, String id, CloudSync.Version v, CloudSync.State now) {
        Context app = a.getApplicationContext();
        CloudSaveStore.Files f = CloudSaveFind.of(app, id);
        if (f == null) { Popups.warning(a, "This game has no card in the library.", "cloud"); return; }
        if (f.inUse()) { Popups.warning(a, "Close the game first: its save is in use.", "cloud"); return; }
        AlertDialog wait = new Sheet(a).setTitle("Older saves").setMessage("Restoring the save from " + when(v.time) + "…").setCancelable(false).show();
        busy.put(id, "Restoring");
        changed(id);
        WORK.execute(() -> {
            String err = null;
            try (SftpRemote r = open(app)) {
                CloudSync.State up = CloudSync.restoreVersion(r, id, v, new Local(f, app, id), now == null ? null : now.hash, device(app), version(), work(app, id));
                CloudPrefs.synced(app, id, up.hash, "down");
                CloudPrefs.cloud(app, id, up);
                CloudPrefs.pending(app, id, false);
            } catch (IOException | RuntimeException e) {
                err = short_(e);
            }
            final String why = err;
            UI.post(() -> {
                busy.remove(id);
                changed(id);
                try { wait.dismiss(); } catch (RuntimeException ignored) { }
                if (a.isFinishing()) return;
                if (why == null) Popups.success(a, "The save from " + when(v.time) + " is back, here and in the cloud.", "cloud");
                else new Sheet(a).setTitle("Save not restored").setMessage(why).setPositiveButton("OK", null).show();
            });
        });
    }

    // ---- Home

    /** Home's mark for a game whose cloud save is not synced (CloudPrefs.attention): a red dot top left of the cover, the build marks keep the right */
    public static View dot(Context c, int markDp) {
        View d = new View(c);
        int s = PUi.dp(c, Math.max(10, markDp * 0.55f));
        d.setBackground(PUi.round(PUi.col(c, R.color.pn_danger), s / 2f, PUi.col(c, R.color.pn_bg), PUi.dp(c, 2)));
        d.setContentDescription("Cloud save not synced");
        android.widget.FrameLayout.LayoutParams lp = new android.widget.FrameLayout.LayoutParams(s, s, android.view.Gravity.TOP | android.view.Gravity.START);
        int m = PUi.dp(c, Math.max(6, Math.round(markDp / 3f)));
        lp.setMargins(m, m, 0, 0);
        d.setLayoutParams(lp);
        return d;
    }

    // ---- every game

    /** One line per game card: its state, as on its page (cached: no server read) */
    static String summaryLine(Context c, String id) {
        TextView probe = new TextView(c);
        paint(probe, id, null);
        return CloudSaveFind.name(c, id) + "\n" + probe.getText();
    }

    /** Settings › Cloud saves › All games: every game's state, and Sync all */
    static void summary(Activity a) {
        if (!CloudPrefs.ready(a)) { Popups.warning(a, "Set up the server and Test it first.", "cloud"); return; }
        List<String> ids = CloudSaveFind.ids(a);
        if (ids.isEmpty()) { Popups.warning(a, "No game in the library yet.", "cloud"); return; }
        CharSequence[] rows = new CharSequence[ids.size()];
        for (int i = 0; i < rows.length; i++) rows[i] = summaryLine(a, ids.get(i));
        new Sheet(a).setTitle("Cloud saves: all games")
                .setItems(rows, (d, i) -> details(a, ids.get(i)))
                .setPositiveButton("Sync all", (d, w) -> syncAll(a, ids))
                .setNegativeButton("Close", null).show();
    }

    /**
     * Each game in turn, without asking: an upload or a download when only one side changed; a game where both changed is marked to choose (its page and
     * Home's dot say so); a game running now is left for after it closes
     */
    static void syncAll(Activity a, List<String> ids) {
        Context app = a.getApplicationContext();
        AlertDialog wait = new Sheet(a).setTitle("Sync all").setMessage("Syncing " + ids.size() + " games…").setCancelable(false).show();
        WORK.execute(() -> {
            int up = 0, down = 0, same = 0, choose = 0, skipped = 0;
            String err = null;
            try (SftpRemote r = open(app)) {
                for (String id : ids) {
                    CloudSaveStore.Files f = CloudSaveFind.of(app, id);
                    if (f == null || busy.containsKey(id) || f.inUse()) { skipped++; continue; }
                    busy.put(id, "Checking");
                    changed(id);
                    try {
                        Local l = new Local(f, app, id);
                        CloudSync.Plan p = CloudSync.plan(r, id, l, CloudPrefs.last(app, id));
                        CloudPrefs.cloud(app, id, p.cloud);
                        switch (p.action) {
                            case NOTHING: if (p.local != null) CloudPrefs.synced(app, id, p.local, "same"); same++; break;
                            case FIRST_UPLOAD: case UPLOAD: {
                                CloudSync.State s = CloudSync.upload(r, id, l, p.cloud == null ? null : p.cloud.hash, device(app), version(), work(app, id));
                                CloudPrefs.synced(app, id, s.hash, "up"); CloudPrefs.cloud(app, id, s); CloudPrefs.pending(app, id, false); up++; break;
                            }
                            case DOWNLOAD: CloudSync.download(r, id, p.cloud, l, work(app, id)); CloudPrefs.synced(app, id, p.cloud.hash, "down"); down++; break;
                            case CONFLICT: CloudPrefs.conflict(app, id, true); choose++; break;
                        }
                        playTime(r, app, id);
                    } catch (IOException | RuntimeException e) {
                        CloudPrefs.error(app, id, short_(e)); skipped++;
                    } finally {
                        busy.remove(id);
                        changed(id);
                    }
                }
            } catch (IOException | RuntimeException e) {
                err = short_(e);
            }
            final String why = err;
            final boolean warn = choose > 0 || skipped > 0;
            final String done = up + " uploaded, " + down + " downloaded, " + same + " already the same" + (choose > 0 ? ", " + choose + " to choose (both changed)" : "")
                    + (skipped > 0 ? ", " + skipped + " not synced" : "") + ".";
            UI.post(() -> {
                try { wait.dismiss(); } catch (RuntimeException ignored) { }
                if (a.isFinishing()) return;
                if (why != null) Popups.warning(a, "Not synced: " + why, "cloud");
                else if (warn) Popups.warning(a, done, "cloud");
                else Popups.success(a, done, "cloud");
            });
        });
    }

    // ---- shared

    static SftpRemote open(Context c) throws IOException {
        try { return connect(c); }
        catch (SftpRemote.Refused e) { CloudPrefs.refused(c, true); throw e; }
    }

    static SftpRemote connect(Context c) throws IOException {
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

    static String version() { return dev.peanuts.app.BuildConfig.VERSION_NAME; }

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
        final CloudSync.LiveLog live;
        Local(CloudSaveStore.Files f, Context c, String id) { this.f = f; this.work = new File(c.getCacheDir(), "cloud-work"); live = CloudPrefs.live(c, id); }
        @Override public CloudSync.LiveLog live() { return live; }
        @Override public String hash() throws IOException { return f.hash(); }
        @Override public long time() { return f.time(); }
        @Override public void pack(File zip) throws IOException { f.pack(new File(work, "pack"), zip); }
        @Override public void restore(File zip) throws IOException { f.restore(zip, new File(work, "restore")); }
    }

}
