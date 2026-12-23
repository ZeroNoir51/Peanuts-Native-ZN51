package dev.peanuts.ftp;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Environment;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;

import dev.peanuts.PeanutsPrefs;

import java.io.File;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Home's FTP button: the FTP server (FtpServer) on the folder of Settings › Library › FTP root (PeanutsPrefs.ftpDir; none set: the shared storage's root),
 * held in the foreground with a notification that says the address, the user and the password, and has Stop. Off until the button turns it on, off again
 * with the button, Stop, or Android's daily limit for this kind of service (onTimeout). User "peanuts"; the password is made once at random and kept
 * (newPassword makes another). Port 2121, else the next free one up to 2129.
 * <p>
 * State is static and read on the main thread: Home's button and the FTP root's row ask {@link #running} and {@link #address}, and hear changes through
 * {@link #watch}.
 */
public final class FtpService extends Service {
    private static final String TAG = "peanuts", CHANNEL = "peanuts_ftp", STOP = "dev.peanuts.ftp.STOP";
    private static final int NOTE = 7120, FIRST_PORT = 2121, LAST_PORT = 2129;
    public static final String USER = "peanuts";

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final List<Runnable> watchers = new CopyOnWriteArrayList<>();
    private static FtpServer server;
    private static String problem;
    private static int clients;

    /** Whether the server is on */
    public static boolean running() { return server != null; }

    /** Why the last start failed, null when it did not */
    public static String problem() { return problem; }

    /** "ftp://192.168.1.20:2121", or null when the server is off; without Wi-Fi or another local network, the port alone */
    public static String address() {
        FtpServer s = server;
        if (s == null) return null;
        String ip = localIp();
        return ip == null ? "port " + s.port() + " (no local network now)" : "ftp://" + ip + ":" + s.port();
    }

    /** The folder served, or null when off */
    public static File root() { FtpServer s = server; return s == null ? null : s.root(); }

    public static int clients() { return clients; }

    /** Runs r on the main thread after each change (on, off, a client came or went); unwatch with the same r */
    public static void watch(Runnable r) { if (!watchers.contains(r)) watchers.add(r); }
    public static void unwatch(Runnable r) { watchers.remove(r); }
    private static void changed() { MAIN.post(() -> { for (Runnable r : watchers) r.run(); }); }

    /** The folder the server serves when it starts: the FTP root, else the shared storage's root */
    public static File rootFor(Context c) {
        String d = PeanutsPrefs.ftpDir(c);
        return d != null ? new File(d) : Environment.getExternalStorageDirectory();
    }

    /** The password, made the first time it is asked for */
    public static String password(Context c) {
        String p = PeanutsPrefs.ftpPassword(c);
        if (p == null) PeanutsPrefs.ftpPassword(c, p = randomPassword());
        return p;
    }

    /** Another password; a server that is on keeps the old one until it starts again */
    public static String newPassword(Context c) {
        String p = randomPassword();
        PeanutsPrefs.ftpPassword(c, p);
        return p;
    }

    static String randomPassword() {
        final String letters = "abcdefghjkmnpqrstuvwxyz23456789";   // no 0/o, 1/l/i: read off a screen and typed on a PC
        SecureRandom r = new SecureRandom();
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < 12; i++) {
            if (i > 0 && i % 4 == 0) s.append('-');
            s.append(letters.charAt(r.nextInt(letters.length())));
        }
        return s.toString();
    }

    /** Turns the server on (the foreground service starts it) */
    public static void start(Context c) {
        problem = null;
        c.getApplicationContext().startForegroundService(new Intent(c, FtpService.class));
    }

    /** Turns it off */
    public static void stop(Context c) { c.getApplicationContext().stopService(new Intent(c, FtpService.class)); }

    /** Settings › Library › FTP root changed: a server that is on starts again on the new folder */
    public static void rootChanged(Context c) { if (running()) { stop(c); MAIN.postDelayed(() -> start(c), 300); } }

    /** The device's address on the local network (Wi-Fi first), null when it has none */
    static String localIp() {
        try {
            List<NetworkInterface> all = Collections.list(NetworkInterface.getNetworkInterfaces());
            List<String> found = new ArrayList<>();
            for (NetworkInterface n : all) {
                if (!n.isUp() || n.isLoopback()) continue;
                for (InetAddress a : Collections.list(n.getInetAddresses())) {
                    if (!(a instanceof Inet4Address) || !FtpServer.local(a) || a.isLoopbackAddress()) continue;
                    if (n.getName().startsWith("wlan")) return a.getHostAddress();
                    found.add(a.getHostAddress());
                }
            }
            return found.isEmpty() ? null : found.get(0);
        } catch (Exception e) {
            return null;
        }
    }

    @Override public int onStartCommand(Intent i, int flags, int startId) {
        if (i != null && STOP.equals(i.getAction())) { stopSelf(); return START_NOT_STICKY; }
        try {
            startForeground(NOTE, note("Starting…"), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } catch (RuntimeException e) {
            fail("Android did not let the FTP server start: " + e.getMessage());
            return START_NOT_STICKY;
        }
        if (server != null) { refresh(); return START_NOT_STICKY; }
        File root = rootFor(this);
        if (!root.isDirectory()) { fail("The FTP root " + root + " is not there. Pick another in Settings › Library."); return START_NOT_STICKY; }
        if (!Environment.isExternalStorageManager()) { fail("The app needs All files access to serve " + root + "."); return START_NOT_STICKY; }
        String password = password(this);
        IOException last = null;
        for (int port = FIRST_PORT; port <= LAST_PORT && server == null; port++) {
            try {
                server = new FtpServer(root, USER, password, port, new FtpServer.Listener() {
                    @Override public void clients(int n) { clients = n; MAIN.post(FtpService.this::refresh); changed(); }
                    @Override public void log(String line) { Log.i(TAG, "ftp: " + line); }
                });
            } catch (IOException e) {
                last = e;
            }
        }
        if (server == null) { fail("No free port between " + FIRST_PORT + " and " + LAST_PORT + ": " + (last != null ? last.getMessage() : "")); return START_NOT_STICKY; }
        Log.i(TAG, "ftp: on, " + address() + ", root " + server.root());
        refresh();
        changed();
        return START_NOT_STICKY;
    }

    private void fail(String why) {
        problem = why;
        Log.w(TAG, "ftp: " + why);
        changed();
        stopSelf();
    }

    private void refresh() {
        if (server == null) return;
        String text = address() + "  ·  user " + USER + "  ·  password " + password(this);
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) nm.notify(NOTE, note(text));
    }

    private Notification note(String text) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) nm.createNotificationChannel(new NotificationChannel(CHANNEL, "FTP server", NotificationManager.IMPORTANCE_LOW));
        String title = server == null ? "FTP server" : clients == 0 ? "FTP server on" : clients == 1 ? "FTP server on: 1 connected" : "FTP server on: " + clients + " connected";
        Notification.Builder b = new Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.stat_sys_upload).setContentTitle(title)
                .setContentText(text).setStyle(new Notification.BigTextStyle().bigText(text + (server != null ? "\nFolder: " + server.root() + "\nOnly devices on your local network can connect. FTP is not encrypted." : "")))
                .setOngoing(true).setOnlyAlertOnce(true);
        Intent open = getPackageManager().getLaunchIntentForPackage(getPackageName());
        if (open != null) b.setContentIntent(PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
        PendingIntent stop = PendingIntent.getService(this, 1, new Intent(this, FtpService.class).setAction(STOP), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        b.addAction(new Notification.Action.Builder(null, "Stop", stop).build());
        return b.build();
    }

    /** Android 15+'s daily limit for this kind of service: the server stops in the seconds Android gives */
    @Override public void onTimeout(int startId, int fgsType) {
        problem = "Android's daily limit for background transfers was reached, so the FTP server stopped.";
        stopSelf();
    }

    @Override public void onDestroy() {
        FtpServer s = server;
        server = null;
        clients = 0;
        if (s != null) { s.close(); Log.i(TAG, "ftp: off"); }
        changed();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent i) { return null; }
}
