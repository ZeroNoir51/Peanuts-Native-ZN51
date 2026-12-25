package dev.peanuts.cloud;
// zn51: new file. What Settings › Cloud saves holds, and each game's cloud save state on this device.

import android.content.Context;
import android.content.SharedPreferences;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/** No password and no key here: the login is the Keystore's key (CloudKey); the server's host key pinned once accepted. */
public final class CloudPrefs {
    private CloudPrefs() {}

    public static final String DEFAULT_FOLDER = "PeanutsNativeZN51";

    static SharedPreferences of(Context c) { return c.getApplicationContext().getSharedPreferences("zn51_cloud", Context.MODE_PRIVATE); }

    // ---- the server

    public static boolean on(Context c) { return of(c).getBoolean("on", false); }
    public static void on(Context c, boolean v) { of(c).edit().putBoolean("on", v).apply(); }
    public static String host(Context c) { return of(c).getString("host", ""); }
    public static int port(Context c) { return of(c).getInt("port", 22); }
    public static String user(Context c) { return of(c).getString("user", ""); }
    public static String folder(Context c) { return of(c).getString("folder", DEFAULT_FOLDER); }
    public static String hostKey(Context c) { return of(c).getString("host_key", null); }
    public static void hostKey(Context c, String k) { of(c).edit().putString("host_key", k).apply(); }

    /** host, port or user changed: the pinned host key is forgotten, as it was another server's */
    public static void server(Context c, String host, int port, String user, String folder) {
        boolean other = !host.equals(host(c)) || port != port(c);
        SharedPreferences.Editor e = of(c).edit().putString("host", host).putInt("port", port).putString("user", user).putString("folder", folder);
        if (other) e.remove("host_key");
        e.apply();
    }

    /** On, with a server and an accepted host key */
    public static boolean ready(Context c) { return on(c) && !host(c).isEmpty() && !user(c).isEmpty() && hostKey(c) != null; }

    // ---- a game's state here

    private static String k(String id, String what) { return what + "_" + id.toUpperCase(Locale.ROOT); }

    /** The hash of the save this device last synced with the cloud; null when it never did */
    public static String last(Context c, String id) { return of(c).getString(k(id, "last"), null); }
    public static long lastTime(Context c, String id) { return of(c).getLong(k(id, "last_time"), 0); }
    public static String lastWay(Context c, String id) { return of(c).getString(k(id, "last_way"), ""); }

    static void synced(Context c, String id, String hash, String way) {
        of(c).edit().putString(k(id, "last"), hash).putLong(k(id, "last_time"), System.currentTimeMillis()).putString(k(id, "last_way"), way)
                .remove(k(id, "error")).remove(k(id, "conflict")).apply();
    }

    public static String error(Context c, String id) { return of(c).getString(k(id, "error"), null); }
    static void error(Context c, String id, String why) { of(c).edit().putString(k(id, "error"), why).apply(); }

    public static boolean conflict(Context c, String id) { return of(c).getBoolean(k(id, "conflict"), false); }
    static void conflict(Context c, String id, boolean v) { of(c).edit().putBoolean(k(id, "conflict"), v).apply(); }

    /** Games played since their save was last checked against the cloud: each is uploaded once its game has closed */
    public static Set<String> pending(Context c) { return new HashSet<>(of(c).getStringSet("pending", new HashSet<>())); }
    public static boolean pending(Context c, String id) { return pending(c).contains(id.toUpperCase(Locale.ROOT)); }

    static void pending(Context c, String id, boolean v) {
        Set<String> s = pending(c);
        if (v) s.add(id.toUpperCase(Locale.ROOT)); else s.remove(id.toUpperCase(Locale.ROOT));
        of(c).edit().putStringSet("pending", s).apply();
    }
}
