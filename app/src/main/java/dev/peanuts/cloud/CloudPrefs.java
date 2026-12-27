package dev.peanuts.cloud;
// zn51: new file. What Settings › Cloud saves holds, and each game's cloud save state on this device.

import android.content.Context;
import android.content.SharedPreferences;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/** No plain password and no key here: the password is sealed with a Keystore key (CloudSecret), the login key is the Keystore's (CloudKey); the server's
 *  host key is pinned once accepted. */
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

    /** "password" (the default) or "key" */
    public static boolean usesKey(Context c) { return "key".equals(of(c).getString("login", "password")); }
    public static void usesKey(Context c, boolean key) { of(c).edit().putString("login", key ? "key" : "password").apply(); }
    public static boolean hasPassword(Context c) { return of(c).getString("password_sealed", null) != null; }

    /** null when none is saved */
    static String password(Context c) throws java.io.IOException {
        String s = of(c).getString("password_sealed", null);
        return s == null ? null : CloudSecret.open(s);
    }

    /** empty: forgotten */
    static void password(Context c, String plain) throws java.io.IOException {
        if (plain == null || plain.isEmpty()) of(c).edit().remove("password_sealed").apply();
        else of(c).edit().putString("password_sealed", CloudSecret.seal(plain)).remove("refused").apply();
    }
    public static void hostKey(Context c, String k) { of(c).edit().putString("host_key", k).apply(); }

    /** host, port or user changed: the pinned host key is forgotten, as it was another server's */
    public static void server(Context c, String host, int port, String user, String folder) {
        boolean other = !host.equals(host(c)) || port != port(c);
        SharedPreferences.Editor e = of(c).edit().putString("host", host).putInt("port", port).putString("user", user).putString("folder", folder);
        if (other) e.remove("host_key");
        e.remove("refused");
        e.apply();
    }

    /** On, with a server and an accepted host key */
    public static boolean ready(Context c) { return on(c) && !host(c).isEmpty() && !user(c).isEmpty() && hostKey(c) != null && (usesKey(c) || hasPassword(c)) && !refused(c); }

    /** The server refused the login: no sync tries again until Settings › Cloud saves is saved or tested (a server may lock out repeated failures) */
    public static boolean refused(Context c) { return of(c).getBoolean("refused", false); }
    static void refused(Context c, boolean v) { of(c).edit().putBoolean("refused", v).apply(); }

    // ---- a game's state here

    private static String k(String id, String what) { return what + "_" + id.toUpperCase(Locale.ROOT); }

    /** The hash of the save this device last synced with the cloud; null when it never did */
    public static String last(Context c, String id) { return of(c).getString(k(id, "last"), null); }
    public static long lastTime(Context c, String id) { return of(c).getLong(k(id, "last_time"), 0); }
    public static String lastWay(Context c, String id) { return of(c).getString(k(id, "last_way"), ""); }

    static void synced(Context c, String id, String hash, String way) {
        live(c, id).clear();   // before last: a stop in between asks at worst
        of(c).edit().putString(k(id, "last"), hash).putLong(k(id, "last_time"), System.currentTimeMillis()).putString(k(id, "last_way"), way)
                .remove(k(id, "error")).remove(k(id, "conflict")).apply();
    }

    /** The live saves this device sent (CloudLive in the game's process writes it, the app's process reads it): a file, not a preference */
    static CloudSync.LiveLog live(Context c, String id) { return new CloudSync.LiveLog(new java.io.File(c.getFilesDir(), "zn51-cloud/live-" + id.toUpperCase(Locale.ROOT))); }

    /** The game's process: the preferences as the app's process last wrote them. It never writes them itself (each process writes the whole file) */
    @SuppressWarnings("deprecation")
    static void reload(Context c) { c.getApplicationContext().getSharedPreferences("zn51_cloud", Context.MODE_MULTI_PROCESS); }

    /** What the server said last of the game's cloud save (state.tsv): which device uploaded it and when; "" and 0 when it was not read yet */
    public static String cloudDevice(Context c, String id) { return of(c).getString(k(id, "cloud_device"), ""); }
    public static long cloudTime(Context c, String id) { return of(c).getLong(k(id, "cloud_time"), 0); }
    public static long cloudRead(Context c, String id) { return of(c).getLong(k(id, "cloud_read"), 0); }

    static void cloud(Context c, String id, CloudSync.State s) {
        SharedPreferences.Editor e = of(c).edit().putLong(k(id, "cloud_read"), System.currentTimeMillis());
        if (s == null) e.remove(k(id, "cloud_device")).remove(k(id, "cloud_time"));
        else e.putString(k(id, "cloud_device"), s.device).putLong(k(id, "cloud_time"), s.time);
        e.apply();
    }

    /** Home's red dot: a game played and not uploaded yet, a conflict, or a login the server refused */
    public static boolean attention(Context c, String id) {
        if (!on(c)) return false;
        if (refused(c)) return pending(c, id) || last(c, id) != null;
        return conflict(c, id) || pending(c, id) && error(c, id) != null;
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
