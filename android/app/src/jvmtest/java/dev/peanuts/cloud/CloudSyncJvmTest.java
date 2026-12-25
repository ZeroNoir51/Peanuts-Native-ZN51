package dev.peanuts.cloud;
// zn51: cloud saves on the JVM (peanuts/tests/test_cloud_saves.py). Args: work folder, then optionally "sftp <host> <port> <user> <authorized_keys file>"
// for the round trip against a real sshd; the test writes the key it logs in with into that authorized_keys file.

import dev.nxnative.android.CloudSaveStore;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

public final class CloudSyncJvmTest {
    static int checks;

    static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
        checks++;
    }

    static void fails(String what, Runnable r) {
        try { r.run(); } catch (RuntimeException e) { if (e.getCause() instanceof IOException) { checks++; return; } throw e; }
        throw new AssertionError(what + ": did not fail");
    }

    interface Io { void run() throws IOException; }

    static Runnable io(Io r) { return () -> { try { r.run(); } catch (IOException e) { throw new RuntimeException(e); } }; }

    /** The server in memory */
    static final class Mem implements CloudSync.Remote {
        final Map<String, byte[]> files = new TreeMap<>();
        @Override public byte[] read(String path) { byte[] b = files.get(path); return b == null ? null : b.clone(); }
        @Override public void write(String path, File from) throws IOException { files.put(path, Files.readAllBytes(from.toPath())); }
        @Override public void write(String path, byte[] data) { files.put(path, data.clone()); }
        @Override public void get(String path, File to) throws IOException {
            byte[] b = files.get(path);
            if (b == null) throw new IOException(path + " is not there");
            Files.write(to.toPath(), b);
        }
        @Override public List<String> list(String dir) {
            List<String> out = new ArrayList<>();
            for (String k : files.keySet()) if (k.startsWith(dir + "/") && k.indexOf('/', dir.length() + 1) < 0) out.add(k.substring(dir.length() + 1));
            return out;
        }
        @Override public void delete(String path) { files.remove(path); }
    }

    /** A device: its save folder, its backups, its work folder */
    static final class Device implements CloudSync.Local {
        final CloudSaveStore.Files f;
        final File work;
        Device(File root) {
            f = new CloudSaveStore.Files(new File(root, "save/0100A5B00BDC6000"), new File(root, "backups"));
            work = new File(root, "work");
            check(f.save.mkdirs(), "save folder made");
        }
        void put(String name, String text) throws IOException {
            File x = new File(f.save, name);
            x.getParentFile().mkdirs();
            Files.write(x.toPath(), text.getBytes(StandardCharsets.UTF_8));
        }
        String text(String name) throws IOException { return new String(Files.readAllBytes(new File(f.save, name).toPath()), StandardCharsets.UTF_8); }
        @Override public String hash() throws IOException { return f.hash(); }
        @Override public long time() { return f.time(); }
        @Override public void pack(File zip) throws IOException { f.pack(new File(work, "pack"), zip); }
        @Override public void restore(File zip) throws IOException { f.restore(zip, new File(work, "restore")); }
    }

    public static void main(String[] args) throws Exception {
        File root = new File(args[0]);
        decide();
        identity();
        roundTrip(new Mem(), new File(root, "mem"));
        if (args.length >= 6 && args[1].equals("sftp")) sftp(root, args[2], Integer.parseInt(args[3]), args[4], new File(args[5]));
        if (args.length >= 8 && args[1].equals("sftp")) password(root, args[2], Integer.parseInt(args[3]), args[6], args[7]);
        System.out.println("ok " + checks);
    }

    static void decide() {
        String a = "a", b = "b", c = "c";
        check(CloudSync.decide(null, null, null) == CloudSync.Action.NOTHING, "nothing anywhere");
        check(CloudSync.decide(a, null, null) == CloudSync.Action.FIRST_UPLOAD, "no cloud save: first upload");
        check(CloudSync.decide(a, null, a) == CloudSync.Action.FIRST_UPLOAD, "cloud save gone: uploaded again");
        check(CloudSync.decide(null, a, null) == CloudSync.Action.DOWNLOAD, "no save here: download");
        check(CloudSync.decide(a, a, null) == CloudSync.Action.NOTHING, "the same on both");
        check(CloudSync.decide(a, a, b) == CloudSync.Action.NOTHING, "the same on both, whatever was synced");
        check(CloudSync.decide(b, a, a) == CloudSync.Action.UPLOAD, "only this device played");
        check(CloudSync.decide(a, b, a) == CloudSync.Action.DOWNLOAD, "only the cloud changed");
        check(CloudSync.decide(b, c, a) == CloudSync.Action.CONFLICT, "both changed");
        check(CloudSync.decide(a, b, null) == CloudSync.Action.CONFLICT, "never synced here and they differ: asked");
    }

    static void identity() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"));
        for (int i = 0; i < 20; i++) {   // r or s with a high bit (an mpint with a leading zero) comes up within a few
            KeyPair k = g.generateKeyPair();
            EcIdentity id = new EcIdentity(k.getPrivate(), (ECPublicKey) k.getPublic(), "test");
            byte[] sig = id.getSignature(("data" + i).getBytes(StandardCharsets.UTF_8));
            check(sig != null && sig.length > 70 && sig.length < 110, "an ssh signature");
            check(id.openSsh().startsWith("ecdsa-sha2-nistp256 AAAAE2VjZHNhLXNoYTItbmlzdHAyNTYAAAAIbmlzdHAyNTYAAABB"), "the authorized_keys line");
            check(id.fingerprint().matches("SHA256:[A-Za-z0-9+/]{43}"), "the fingerprint");
        }
    }

    static void roundTrip(CloudSync.Remote r, File root) throws Exception {
        String id = "0100A5B00BDC6000";
        Device odin = new Device(new File(root, "odin")), pc = new Device(new File(root, "pc"));
        File wo = new File(root, "odin/up"), wp = new File(root, "pc/up");

        // the Odin's first start: the cloud has none, the save goes up
        odin.put("save00.ff7", "midgar");
        odin.put("sub/opts.bin", "60fps");
        CloudSync.Plan p = CloudSync.plan(r, id, odin, null);
        check(p.action == CloudSync.Action.FIRST_UPLOAD && p.cloud == null, "first upload");
        CloudSync.State s1 = CloudSync.upload(r, id, odin, null, "Odin 3", "0.2.1.4", wo);
        check(s1.hash.equals(odin.hash()) && s1.parent.isEmpty() && s1.device.equals("Odin 3"), "the state says what went up");
        String odinLast = s1.hash;
        check(CloudSync.cloud(r, id).hash.equals(s1.hash), "the server's state reads back");
        check(CloudSync.plan(r, id, odin, odinLast).action == CloudSync.Action.NOTHING, "nothing to do after the upload");

        // a second device with no save: downloads it
        p = CloudSync.plan(r, id, pc, null);
        check(p.action == CloudSync.Action.DOWNLOAD, "a new device downloads");
        CloudSync.download(r, id, p.cloud, pc, wp);
        check(pc.text("save00.ff7").equals("midgar") && pc.text("sub/opts.bin").equals("60fps"), "the files came down");
        String pcLast = p.cloud.hash;

        // the PC plays, uploads; the Odin then only downloads
        pc.put("save00.ff7", "kalm");
        p = CloudSync.plan(r, id, pc, pcLast);
        check(p.action == CloudSync.Action.UPLOAD, "only the PC changed: upload");
        CloudSync.State s2 = CloudSync.upload(r, id, pc, p.cloud.hash, "PC", "x", wp);
        check(s2.parent.equals(s1.hash), "the new state names the one it replaced");
        pcLast = s2.hash;
        p = CloudSync.plan(r, id, odin, odinLast);
        check(p.action == CloudSync.Action.DOWNLOAD, "only the cloud changed: the Odin downloads");
        CloudSync.download(r, id, p.cloud, odin, wo);
        check(odin.text("save00.ff7").equals("kalm"), "the Odin has the PC's save");
        odinLast = p.cloud.hash;
        File[] before = odin.f.backups.listFiles();
        check(before != null && before.length > 0, "the Odin's save was backed up before the download replaced it");

        // both play apart: a conflict, and an upload decided on an old state is refused
        odin.put("save00.ff7", "junon-odin");
        pc.put("save00.ff7", "junon-pc");
        CloudSync.upload(r, id, pc, pcLast, "PC", "x", wp);
        p = CloudSync.plan(r, id, odin, odinLast);
        check(p.action == CloudSync.Action.CONFLICT, "both changed: conflict");
        final String stale = odinLast;
        fails("an upload over a state that changed", io(() -> CloudSync.upload(r, id, odin, stale, "Odin 3", "x", wo)));
        // the player keeps this device's: an upload decided on the state just read
        CloudSync.State s4 = CloudSync.upload(r, id, odin, p.cloud.hash, "Odin 3", "x", wo);
        check(CloudSync.cloud(r, id).hash.equals(s4.hash), "the Odin's save is the cloud's");

        // history: the newest KEEP zips stay, the current one always (here an old name, as a clock set back would make it)
        String d = "saves/" + id;
        for (int i = 0; i < 14; i++) r.write(d + "/2026010" + (i % 9 + 1) + "-0000" + String.format("%02d", i) + "-0123456789ab.zip", new byte[] {1});
        CloudSync.State cur = CloudSync.cloud(r, id);
        String oldest = "20260101-000000-0123456789ab.zip";
        CloudSync.trim(r, d, oldest);
        int zips = 0;
        boolean hasCur = false, hasOld = false;
        for (String n : r.list(d)) { if (n.endsWith(".zip")) zips++; if (n.equals(cur.zip)) hasCur = true; if (n.equals(oldest)) hasOld = true; }
        check(zips == CloudSync.KEEP && hasOld && hasCur, "history trimmed to " + CloudSync.KEEP + " with the current zip: " + zips);
        CloudSync.trim(r, d, cur.zip);

        // a damaged zip on the server is refused and the save left as it was
        String keep = pc.text("save00.ff7");
        CloudSync.State bad = CloudSync.cloud(r, id);
        r.write("saves/" + id + "/" + bad.zip, "not a zip".getBytes(StandardCharsets.UTF_8));
        fails("a zip that does not match its SHA-256", io(() -> CloudSync.download(r, id, bad, pc, wp)));
        check(pc.text("save00.ff7").equals(keep), "the save untouched after a refused download");
    }

    /** The password login: the host key still checked first, a wrong password refused in words, the right one doing the whole round trip */
    static void password(File root, String host, int port, String user, String pw) throws Exception {
        String base = "PeanutsNativeZN51-" + Long.toHexString(System.nanoTime());
        String pin;
        try { SftpRemote.open(host, port, user, null, pw, null, base).close(); throw new AssertionError("an unpinned host was accepted"); }
        catch (SftpRemote.UnknownHost e) { pin = e.key; check(!e.changed, "password login: the unknown host shown before the password is sent"); }
        try { SftpRemote.open(host, port, user, null, pw + "x", pin, base).close(); throw new AssertionError("a wrong password logged in"); }
        catch (SftpRemote.UnknownHost e) { throw new AssertionError("the pinned host was refused"); }
        catch (IOException e) { check(e.getMessage().equals("the server refused the user or the password"), "a wrong password: " + e.getMessage()); }
        try (SftpRemote r = SftpRemote.open(host, port, user, null, pw, pin, base)) {
            roundTrip(r, new File(root, "sftp-password"));
        }
        System.out.println("password-base " + base);
    }

    static void sftp(File root, String host, int port, String user, File authorized) throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair k = g.generateKeyPair();
        EcIdentity id = new EcIdentity(k.getPrivate(), (ECPublicKey) k.getPublic(), "peanuts-zn51-test");
        String base = "PeanutsNativeZN51-" + Long.toHexString(System.nanoTime());

        // the key not in authorized_keys yet: an unknown host first, then a refused login once the host is pinned
        String pin;
        try { SftpRemote.open(host, port, user, id, null, base).close(); throw new AssertionError("an unpinned host was accepted"); }
        catch (SftpRemote.UnknownHost e) { pin = e.key; check(!e.changed && e.fingerprint().startsWith("SHA256:"), "unknown host: its key shown"); }
        try { SftpRemote.open(host, port, user, id, pin, base).close(); throw new AssertionError("a key not in authorized_keys logged in"); }
        catch (SftpRemote.UnknownHost e) { throw new AssertionError("the pinned host was refused"); }
        catch (IOException e) { check(e.getMessage().contains("refused the key"), "a key the server does not know: " + e.getMessage()); }

        Files.write(authorized.toPath(), (id.openSsh() + "\n").getBytes(StandardCharsets.UTF_8));
        String other = pin.substring(0, pin.indexOf(' ') + 1) + java.util.Base64.getEncoder().encodeToString(new byte[64]);
        try { SftpRemote.open(host, port, user, id, other, base).close(); throw new AssertionError("a changed host key was accepted"); }
        catch (SftpRemote.UnknownHost e) { check(e.changed, "a host key that differs from the pin is refused"); }

        try (SftpRemote r = SftpRemote.open(host, port, user, id, pin, base)) {
            check(r.read("nothing/here") == null, "a missing file reads as null");
            check(r.list("nothing").isEmpty(), "a missing folder lists empty");
            roundTrip(r, new File(root, "sftp"));
        }
    }
}
