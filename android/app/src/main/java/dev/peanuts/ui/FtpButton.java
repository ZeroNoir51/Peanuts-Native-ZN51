package dev.peanuts.ui;

import android.app.Activity;
import android.graphics.drawable.Drawable;
import android.os.Environment;
import android.view.View;
import android.widget.ImageView;
import android.widget.Toast;

import dev.nxnative.android.R;
import dev.peanuts.ftp.FtpService;

import java.lang.ref.WeakReference;

/**
 * Home's FTP button, on the bar's top right before FAQ (MainActivity.headerButtons): a switch for the FTP server (dev.peanuts.ftp.FtpService) on the folder
 * of Settings › Library › FTP root. Off: the FTP icon in the text's colour. On: the icon in the accent colour and the address beside it; a press then shows
 * how to connect (address, user, password, folder) with Turn off, New password and Close. Turning it on without All files access asks for it first.
 */
public final class FtpButton {
    private FtpButton() {}

    private static WeakReference<HomeBar.Item> shown = new WeakReference<>(null);
    private static final Runnable WATCH = FtpButton::update;
    /** Turned on from this button and not yet seen on or failed: the connection sheet opens once it is on, a failure is said */
    private static WeakReference<Activity> waiting = new WeakReference<>(null);

    public static HomeBar.Item make(Activity a) {
        HomeBar.Item b = HomeBar.item(a, R.drawable.ic_ftp, "FTP server", "FTP server", null, Haptics.on(Haptics.Word.CLICK, v -> press(a)));
        shown = new WeakReference<>(b);
        FtpService.watch(WATCH);
        update();
        return b;
    }

    private static void press(Activity a) {
        if (FtpService.running()) { details(a); return; }
        if (!Environment.isExternalStorageManager()) {
            LibrarySettings.askAccess(a, "The FTP server shares the files in " + FtpService.rootFor(a) + " with your PC. For that the app needs All files access. Allow it, then press FTP again.");
            return;
        }
        waiting = new WeakReference<>(a);
        try {
            FtpService.start(a);
        } catch (RuntimeException e) {
            waiting = new WeakReference<>(null);
            Toasts.makeText(a, "The FTP server did not start: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    /** How to connect, with Turn off */
    private static void details(Activity a) {
        String pass = FtpService.password(a);
        int n = FtpService.clients();
        String msg = "Address: " + FtpService.address()
                + "\nUser: " + FtpService.USER
                + "\nPassword: " + pass
                + "\nFolder: " + FtpService.root()
                + (n == 0 ? "" : n == 1 ? "\n\n1 device connected." : "\n\n" + n + " devices connected.")
                + "\n\nOpen the address in your PC's FTP client (WinSCP, FileZilla, or Windows Explorer) in passive mode. Only devices on your local network can "
                + "connect, and FTP is not encrypted: turn it off when you are done.";
        new Sheet(a).setTitle("FTP server on").setMessage(msg)
                .setPositiveButton("Turn off", (d, w) -> FtpService.stop(a))
                .setNeutralButton("New password", (d, w) -> {
                    String p = FtpService.newPassword(a);
                    FtpService.stop(a);
                    Toasts.makeText(a, "New password: " + p + ". Press FTP to turn the server on again.", Toast.LENGTH_LONG).show();
                })
                .setNegativeButton("Close", null).show();
    }

    /** The button as the server is now; the sheet or the failure for a start this button asked for */
    private static void update() {
        HomeBar.Item b = shown.get();
        boolean on = FtpService.running();
        if (b != null) {
            Drawable icon = PUi.icon(b.getContext(), R.drawable.ic_ftp, on ? R.color.bn_accent : R.color.bn_text);
            ((ImageView) b.getChildAt(0)).setImageDrawable(icon);
            String addr = FtpService.address();
            b.word.setText(on && addr != null ? addr.replace("ftp://", "") : "");
            b.word.setVisibility(on ? View.VISIBLE : View.GONE);
            b.name = on ? "FTP server: on" : "FTP server: off";
            b.setContentDescription(on ? "FTP server on, " + addr + ". Press for the password or to turn it off" : "FTP server off. Press to turn it on");
        }
        Activity a = waiting.get();
        if (a == null || a.isFinishing()) return;
        if (on) { waiting = new WeakReference<>(null); details(a); }
        else if (FtpService.problem() != null) {
            waiting = new WeakReference<>(null);
            new Sheet(a).setTitle("FTP server not started").setMessage(FtpService.problem()).setPositiveButton("OK", null).show();
        }
    }
}
