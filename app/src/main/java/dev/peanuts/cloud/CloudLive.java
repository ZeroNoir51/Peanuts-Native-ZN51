package dev.peanuts.cloud;
// zn51: new file. A save made while the game runs goes to the cloud at once, as its current save only (CloudSync.live). Hooks (each one line, tagged zn51):
// SaveGuard's backup (the Save timeline's copy) and InGamePanel.backup (the game menu's Back up the save).

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import java.io.File;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

import dev.peanuts.app.CloudSaveFind;
import dev.peanuts.app.CloudSaveStore;

/**
 * Runs in the game's process, on one background thread. What goes up is the finished copy of the save, never the save itself. The newest copy waiting wins.
 * A failure stops nothing and is only told in the Peanuts tab: the next save, or the game's end, brings the save up. An arrow shows at the bottom
 * right: yellow while the save goes up, green once the server has it, then it fades out. One that never turned green did not arrive.
 */
public final class CloudLive {
    private CloudLive() {}

    private static final ExecutorService WORK = Executors.newSingleThreadExecutor(r -> new Thread(() -> {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
        r.run();
    }, "zn51-cloud-live"));
    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static final AtomicReference<Runnable> next = new AtomicReference<>();
    static final long ARROW_MS = 2500;
    private static final int YELLOW = 0xFFFFC83D, GREEN = 0xFF35D05A;
    private static volatile String note;
    private static volatile boolean refused;   // the server refused the login: not tried again while this process lives (it may lock out repeated failures)

    /** The Peanuts tab's words on the last one, null before the first */
    public static String note() { return note; }

    /** copy: a finished backup of save, the running game's. shown: the screen now (UI thread), for the arrow; done runs on the UI thread */
    public static void saved(Context c, String titleId, File save, File copy, java.util.function.Supplier<Activity> shown, Runnable done) {
        Context app = c.getApplicationContext();
        String id = CloudSaves.id(titleId);
        next.set(() -> {
            CloudPrefs.reload(app);
            if (refused || !CloudPrefs.ready(app)) return;
            boolean ok = false;
            File work = new File(app.getCacheDir(), "cloud-live"), zip = new File(work, id + ".zip");
            try {
                CloudSaveStore.Files f = CloudSaveFind.of(app, id);
                if (f == null || !f.save.getCanonicalFile().equals(save.getCanonicalFile())) return;   // not the save the cloud follows
                if (!work.isDirectory() && !work.mkdirs()) throw new IOException("cannot make " + work);
                UI.post(() -> arrow(shown.get()));
                String hash = CloudSaveStore.packBackup(copy, zip);
                try (SftpRemote r = CloudSaves.connect(app)) {
                    CloudSync.live(r, id, hash, zip, CloudPrefs.last(app, id), CloudPrefs.live(app, id), CloudSaves.device(app), CloudSaves.version());
                }
                ok = true;
                note = "The last save is in the cloud.";
            } catch (SftpRemote.Refused e) {
                refused = true;
                note = "Not in the cloud: the server refused the login.";
            } catch (CloudSync.Changed e) {
                note = "Not in the cloud: another device saved there meanwhile. You choose at the next start.";
            } catch (IOException | RuntimeException e) {
                android.util.Log.w("peanuts", "cloud live save of " + id + ": " + CloudSaves.short_(e));
                note = "Not in the cloud yet: " + CloudSaves.short_(e) + ". It goes up with the next save or when the game closes.";
            } finally {
                if (zip.exists() && !zip.delete()) zip.deleteOnExit();
            }
            boolean good = ok;
            UI.post(() -> {
                arrived(good);
                if (done != null) done.run();
            });
        });
        WORK.execute(() -> { Runnable r = next.getAndSet(null); if (r != null) r.run(); });
    }

    private static Arrow arrow;   // UI thread: the one shown

    /** Yellow, until arrived */
    private static void arrow(Activity a) {
        if (arrow != null) { gone(arrow); arrow = null; }
        if (a == null || a.isFinishing() || a.isDestroyed()) return;
        ViewGroup content = a.findViewById(android.R.id.content);
        if (content == null) return;
        float dp = a.getResources().getDisplayMetrics().density;
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(Math.round(26 * dp), Math.round(26 * dp), Gravity.BOTTOM | Gravity.RIGHT);
        lp.setMargins(0, 0, Math.round(18 * dp), Math.round(18 * dp));
        arrow = new Arrow(a);
        content.addView(arrow, lp);
        arrow.setAlpha(0);
        arrow.animate().alpha(1).setDuration(200).start();
    }

    /** ok: green for ARROW_MS, then it fades; not: the yellow one fades now */
    private static void arrived(boolean ok) {
        Arrow v = arrow;
        arrow = null;
        if (v == null) return;
        if (ok) { v.color = GREEN; v.invalidate(); }
        UI.postDelayed(() -> v.animate().alpha(0).setDuration(700).withEndAction(() -> gone(v)).start(), ok ? ARROW_MS : 0);
    }

    private static void gone(View v) { if (v.getParent() instanceof ViewGroup) ((ViewGroup) v.getParent()).removeView(v); }

    /** An arrow up with a dark edge, so it reads on any picture; it takes no touch */
    private static final class Arrow extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        int color = YELLOW;

        Arrow(Context c) {
            super(c);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        @Override protected void onDraw(Canvas g) {
            float s = getWidth() / 24f;
            float[] xy = {12, 3, 20, 12, 15, 12, 15, 21, 9, 21, 9, 12, 4, 12};
            path.reset();
            path.moveTo(xy[0] * s, xy[1] * s);
            for (int i = 2; i < xy.length; i += 2) path.lineTo(xy[i] * s, xy[i + 1] * s);
            path.close();
            p.setStrokeJoin(Paint.Join.ROUND);
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(3 * s); p.setColor(0xC0000000);
            g.drawPath(path, p);
            p.setStyle(Paint.Style.FILL); p.setColor(color);
            g.drawPath(path, p);
        }
    }
}
