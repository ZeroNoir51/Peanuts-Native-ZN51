package dev.peanuts.cloud;
// zn51: new file. Settings › Library › Cloud saves: the seedbox's SFTP login, the app's public key to add on it, the server's key to accept, and a test.

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import dev.peanuts.ui.PUi;
import dev.peanuts.ui.Popups;
import dev.peanuts.ui.Sheet;

/**
 * Two logins: the user's password (the default), kept sealed with a Keystore key (CloudSecret) and never shown again; or the app's own key (CloudKey),
 * whose public half is shown to copy into the server's ~/.ssh/authorized_keys. Either way the first test shows the server's key fingerprint to accept
 * (before any password is sent); from then on a server with another key is refused until it is accepted again here.
 */
public final class CloudSettings {
    private CloudSettings() {}

    private static final ExecutorService WORK = Executors.newSingleThreadExecutor(r -> new Thread(r, "zn51-cloud-settings"));
    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static PUi.Setting row;

    /** Settings › Library's row */
    public static PUi.Setting row(Activity a) {
        row = new PUi.Setting(a, "☁", "Cloud saves", v -> open(a)).value(value(a)).chevron(a);
        return row;
    }

    static String value(Context c) {
        if (!CloudPrefs.on(c)) return "Off";
        if (CloudPrefs.refused(c)) return "The server refused the login: check the user and the password, then Test";
        if (CloudPrefs.host(c).isEmpty() || CloudPrefs.user(c).isEmpty()) return "On, no server set";
        String who = "Seedbox: " + CloudPrefs.user(c) + "@" + CloudPrefs.host(c) + (CloudPrefs.usesKey(c) ? " (key)" : "");
        if (!CloudPrefs.usesKey(c) && !CloudPrefs.hasPassword(c)) return who + " (no password saved)";
        return CloudPrefs.hostKey(c) == null ? who + " (test the connection to accept it)" : who;
    }

    private static void refreshRow(Context c) { if (row != null) row.value(value(c)); }

    public static void open(Activity a) {
        Sheet.Body box = new Sheet.Body(a);
        box.note("Each game's save is checked against the server before it starts from this app, and uploaded after it closes. Kept in <folder>/saves/<title ID>. "
                + CloudSync.KEPT);
        TextView all = PUi.small(a, "All games' cloud saves, and Sync all ›");
        all.setTextColor(PUi.col(a, dev.nxnative.android.R.color.bn_text));
        all.setFocusable(true);
        all.setClickable(true);
        all.setPadding(0, PUi.dp(a, 6), 0, PUi.dp(a, 6));
        all.setOnClickListener(v -> CloudSaves.summary(a));
        box.row(all);
        Switch on = new Switch(a);
        on.setText("Seedbox (SFTP)");
        on.setChecked(CloudPrefs.on(a));
        box.row(on);
        EditText host = field(a, box, "Server", CloudPrefs.host(a), "e.g. myname.server.usbx.me", InputType.TYPE_TEXT_VARIATION_URI);
        EditText port = field(a, box, "SSH port", Integer.toString(CloudPrefs.port(a)), "22", InputType.TYPE_CLASS_NUMBER);
        EditText user = field(a, box, "User", CloudPrefs.user(a), "your seedbox user", InputType.TYPE_TEXT_VARIATION_NORMAL);
        box.group(label(a, "Login"));
        LinearLayout pwBox = new LinearLayout(a), keyBox = new LinearLayout(a);
        pwBox.setOrientation(LinearLayout.VERTICAL);
        keyBox.setOrientation(LinearLayout.VERTICAL);
        boolean[] useKey = {CloudPrefs.usesKey(a)};
        Runnable shown = () -> { pwBox.setVisibility(useKey[0] ? View.GONE : View.VISIBLE); keyBox.setVisibility(useKey[0] ? View.VISIBLE : View.GONE); };
        box.under(Sheet.tabs(a, new String[] {"Password", "Key"}, useKey[0] ? 1 : 0, i -> { useKey[0] = i == 1; shown.run(); }));
        EditText password = new EditText(a);
        password.setSingleLine(true);
        password.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        password.setHint(CloudPrefs.hasPassword(a) ? "Saved (type to change it)" : "your seedbox password");
        password.setContentDescription("Password");
        pwBox.addView(password, PUi.fill());
        TextView pwNote = PUi.small(a, "Sent only inside the encrypted SSH connection, and only to the server you accepted. Kept on this device encrypted with a Keystore key, never shown again.");
        pwNote.setPadding(0, PUi.dp(a, 6), 0, 0);
        pwBox.addView(pwNote, PUi.fill());
        box.under(pwBox);
        box.under(keyBox);
        EditText folder = field(a, box, "Folder", CloudPrefs.folder(a), CloudPrefs.DEFAULT_FOLDER, InputType.TYPE_TEXT_VARIATION_URI);
        box.note("The folder is in the user's home, outside media/, so Plex and qBittorrent never touch it.");

        TextView pub = PUi.small(a, "Making the key…");
        pub.setTypeface(Typeface.MONOSPACE);
        pub.setTextIsSelectable(true);
        keyBox.addView(PUi.section(a, "This app's key"), PUi.fill());
        keyBox.addView(pub, PUi.fill());
        TextView keyNote = PUi.small(a, "Tap to copy, then add this line to ~/.ssh/authorized_keys on the server. It is a public key: safe to copy. Its private half stays in this device's Keystore.");
        keyNote.setPadding(0, PUi.dp(a, 6), 0, 0);
        keyBox.addView(keyNote, PUi.fill());
        shown.run();
        TextView server = PUi.small(a, hostLine(a));
        box.group(label(a, "Server's key"));
        box.under(server);

        AlertDialog[] d = {null};
        String[] line = {null};
        WORK.execute(() -> {
            String text;
            try { EcIdentity id = CloudKey.identity(a); line[0] = id.openSsh(); text = line[0] + "\n" + id.fingerprint(); }
            catch (IOException e) { text = e.getMessage(); }
            final String t = text;
            UI.post(() -> pub.setText(t));
        });
        Runnable save = () -> {
            int p = 22;
            try { p = Integer.parseInt(port.getText().toString().trim()); } catch (NumberFormatException ignored) { }
            String f = folder.getText().toString().trim().replaceAll("^/+|/+$", "");
            CloudPrefs.server(a, host.getText().toString().trim(), p <= 0 || p > 65535 ? 22 : p, user.getText().toString().trim(), f.isEmpty() ? CloudPrefs.DEFAULT_FOLDER : f);
            CloudPrefs.on(a, on.isChecked());
            CloudPrefs.usesKey(a, useKey[0]);
            String pw = password.getText().toString();
            if (!pw.isEmpty()) {
                try { CloudPrefs.password(a, pw); password.setText(""); password.setHint("Saved (type to change it)"); }
                catch (IOException e) { Popups.warning(a, e.getMessage(), "cloud"); }
            }
            server.setText(hostLine(a));
            refreshRow(a);
        };
        Sheet s = new Sheet(a).setTitle("Cloud saves").setView(box)
                .setPositiveButton("Save", (x, w) -> save.run())
                .setNeutralButton("Test", null)
                .setNegativeButton("Cancel", null);
        d[0] = s.show();
        d[0].getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> { save.run(); test(a, server); });
        pub.setOnLongClickListener(v -> { copy(a, line[0]); return true; });
        pub.setOnClickListener(v -> copy(a, line[0]));
    }

    private static String hostLine(Context c) {
        String k = CloudPrefs.hostKey(c);
        return k == null ? "Not accepted yet: Test shows it to accept." : k.substring(0, k.indexOf(' ')) + " " + SftpRemote.fingerprintOf(k);
    }

    private static void copy(Activity a, String s) {
        if (s == null) return;
        ClipboardManager cm = (ClipboardManager) a.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("Peanuts zn51 public key", s));
        Popups.info(a, "Public key copied.", "cloud-key");
    }

    /** Logs in and lists the folder; an unknown server key is shown to accept, then tried again */
    private static void test(Activity a, TextView server) {
        if (CloudPrefs.host(a).isEmpty() || CloudPrefs.user(a).isEmpty()) { Popups.warning(a, "Set the server and the user first.", "cloud"); return; }
        if (!CloudPrefs.usesKey(a) && !CloudPrefs.hasPassword(a)) { Popups.warning(a, "Type the password first.", "cloud"); return; }
        CloudPrefs.refused(a, false);   // the player asked: one try
        AlertDialog wait = new Sheet(a).setTitle("Cloud saves").setMessage("Connecting to " + CloudPrefs.host(a) + "…").setCancelable(false).show();
        WORK.execute(() -> {
            String ok = null, bad = null; SftpRemote.UnknownHost unknown = null;
            try (SftpRemote r = CloudSaves.open(a)) {
                r.write(".peanuts-zn51-test", ("written by Peanuts zn51 " + CloudSaves.device(a) + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
                r.delete(".peanuts-zn51-test");
                ok = "Connected. The app can write in " + CloudPrefs.folder(a) + " on the server.";
            } catch (SftpRemote.UnknownHost e) {
                unknown = e;
            } catch (IOException | RuntimeException e) {
                bad = CloudSaves.short_(e);
            }
            final String good = ok, why = bad; final SftpRemote.UnknownHost u = unknown;
            UI.post(() -> {
                try { wait.dismiss(); } catch (RuntimeException ignored) { }
                if (a.isFinishing()) return;
                if (u != null) { accept(a, u, server); return; }
                if (good != null) { new Sheet(a).setTitle("Cloud saves").setMessage(good).setPositiveButton("OK", null).show(); CloudSaves.onHome(a); }
                else new Sheet(a).setTitle("Could not connect").setMessage(why).setPositiveButton("OK", null).show();
            });
        });
    }

    private static void accept(Activity a, SftpRemote.UnknownHost u, TextView server) {
        String type = u.key.substring(0, u.key.indexOf(' '));
        String msg = (u.changed
                ? "The server's key is NOT the one you accepted before. That happens when the seedbox is reinstalled or moved, or when something sits between you and it. Accept it only if you know why it changed.\n\n"
                : "First connection to this server. Check that its key is the seedbox's: on the server, ssh-keygen -lf /etc/ssh/ssh_host_" + keyFile(type) + "_key.pub shows the same fingerprint.\n\n")
                + type + "\n" + u.fingerprint();
        new Sheet(a).setTitle(u.changed ? "The server's key changed" : "Accept this server?").setMessage(msg)
                .setPositiveButton("Accept", (d, w) -> { CloudPrefs.hostKey(a, u.key); server.setText(hostLine(a)); refreshRow(a); test(a, server); })
                .setNegativeButton("Cancel", null).show();
    }

    private static String keyFile(String type) {
        if (type.startsWith("ecdsa")) return "ecdsa";
        if (type.startsWith("rsa") || type.equals("ssh-rsa")) return "rsa";
        return "ecdsa";
    }

    private static TextView label(Context c, String s) { return PUi.section(c, s); }

    private static EditText field(Activity a, Sheet.Body box, String name, String value, String hint, int variation) {
        box.group(label(a, name));
        EditText e = new EditText(a);
        e.setSingleLine(true);
        e.setInputType((variation == InputType.TYPE_CLASS_NUMBER ? 0 : InputType.TYPE_CLASS_TEXT) | variation | (variation == InputType.TYPE_CLASS_NUMBER ? 0 : InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS));
        e.setText(value);
        e.setHint(hint);
        e.setContentDescription(name);
        box.under(e);
        return e;
    }
}
