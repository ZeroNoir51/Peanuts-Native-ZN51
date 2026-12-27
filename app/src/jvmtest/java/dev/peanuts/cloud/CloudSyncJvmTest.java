package dev.peanuts.cloud;
// zn51: cloud saves on the JVM (tests/test_cloud_saves.py). Args: work folder, then optionally "sftp <host> <port> <user> <authorized_keys file>"
// for the round trip against a real sshd; the test writes the key it logs in with into that authorized_keys file.

import dev.peanuts.app.CloudSaveStore;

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
        final CloudSync.LiveLog log;
        @Override public CloudSync.LiveLog live() { return log; }
        final CloudSaveStore.Files f;
        final File work;
        Device(File root) {
            f = new CloudSaveStore.Files(new File(root, "save/0100A5B00BDC6000"), new File(root, "backups"));
            work = new File(root, "work");
            log = new CloudSync.LiveLog(new File(root, "log/live"));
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
        retention();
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

    static String z(long t, int k) { return CloudSync.stamp(t) + "-" + String.format("%012x", k) + ".zip"; }

    /** Which zips stay: the newest KEEP, the newest of each of the last DAYS days, the newest of each month, the current one */
    static void retention() {
        long day = 86_400_000L, now = CloudSync.stampTime("20261225-180000-000000000000.zip");
        // an afternoon of 25 uploads (a broken save uploaded again and again), yesterday's, and one from two months ago
        List<String> zs = new ArrayList<>();
        for (int i = 0; i < 25; i++) zs.add(z(now - i * 60_000L, i));
        String yesterday = z(now - day, 100), october = z(now - 61 * day, 101);
        zs.add(yesterday); zs.add(october);
        java.util.Set<String> k = CloudSync.keep(zs, zs.get(0));
        check(k.size() == CloudSync.KEEP + 2 && k.contains(yesterday) && k.contains(october), "an afternoon of uploads keeps yesterday's and October's: " + k.size());
        for (int i = 0; i < 25; i++) check(k.contains(zs.get(i)) == (i < CloudSync.KEEP), "today: the newest " + CloudSync.KEEP + " only");
        // one a day for 90 days: the last DAYS + 1 days, then one per older month
        zs.clear();
        for (int i = 0; i < 90; i++) zs.add(z(now - i * day, i));
        k = CloudSync.keep(zs, zs.get(0));
        for (int i = 0; i <= CloudSync.DAYS; i++) check(k.contains(zs.get(i)), "day " + i + " kept");
        java.util.Set<String> months = new java.util.HashSet<>();
        for (int i = CloudSync.DAYS + 1; i < 90; i++) if (k.contains(zs.get(i))) check(months.add(zs.get(i).substring(0, 6)), "one per month past " + CloudSync.DAYS + " days");
        check(months.size() >= 2, "the older months each keep one");
        // the current save stays even when it is old (a restore of an old one makes a new zip, but a clock set back could name one so)
        String ancient = z(now - 400 * day, 7);
        zs.add(ancient);
        check(CloudSync.keep(zs, ancient).contains(ancient), "the current zip always stays");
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

    /** A save made while the game runs: the finished backup of it goes up, as CloudLive does */
    static CloudSync.State live(CloudSync.Remote r, String id, Device d, String last, String name) throws IOException {
        File at = new File(d.work, "guard-" + System.nanoTime()), zip = new File(d.work, "live.zip");
        d.work.mkdirs();
        File copy = d.f.backupForTest(at);
        String hash = CloudSaveStore.packBackup(copy, zip);
        check(hash.equals(d.hash()), "the backup's hash is the save's");
        return CloudSync.live(r, id, hash, zip, last, d.log, name, "x");
    }

    static java.util.Set<String> zips(CloudSync.Remote r, String id) throws IOException {
        java.util.Set<String> out = new java.util.TreeSet<>();
        for (String n : r.list("saves/" + id)) if (n.endsWith(".zip")) out.add(n);
        return out;
    }

    static String history(CloudSync.Remote r, String id) throws IOException { return new String(r.read("saves/" + id + "/" + CloudSync.HISTORY), StandardCharsets.UTF_8); }

    /** Saves sent while playing: the cloud's newest each time, and no kept zip gives way to them */
    static void livePlay(CloudSync.Remote r, File root) throws Exception {
        String id = "0100A5B00BDC6001";
        Device odin = new Device(new File(root, "l-odin")), thor = new Device(new File(root, "l-thor"));
        File wo = new File(root, "l-odin/up"), wt = new File(root, "l-thor/up");
        // a full history: KEEP kept saves
        String last = null;
        for (int i = 0; i < CloudSync.KEEP; i++) { odin.put("s", "kept" + i); last = CloudSync.upload(r, id, odin, last, "Odin", "x", wo).hash; }
        java.util.Set<String> kept = zips(r, id);
        String hist = history(r, id);
        check(kept.size() == CloudSync.KEEP, "the kept saves: " + kept.size());

        // 15 saves while playing: one zip more, the newest; the kept ones and the history untouched
        CloudSync.State l = null;
        for (int i = 0; i < 15; i++) {
            odin.put("s", "live" + i);
            l = live(r, id, odin, last, "Odin");
            java.util.Set<String> z = zips(r, id);
            check(z.containsAll(kept) && z.size() == kept.size() + 1 && z.contains(l.zip), "live " + i + ": the kept saves all stay, one live zip: " + z.size());
        }
        check(CloudSync.cloud(r, id).live && CloudSync.cloud(r, id).hash.equals(odin.hash()) && history(r, id).equals(hist), "the live save is the cloud's current, with no line in the history");
        check(live(r, id, odin, last, "Odin") == null, "the same save again: nothing sent");
        List<CloudSync.Version> vs = CloudSync.versions(r, id);
        check(vs.size() == CloudSync.KEEP + 1 && vs.get(0).live && vs.get(0).device.equals("Odin") && !vs.get(1).live, "Older saves shows it first, as sent while playing");

        // the game closes with that save: it becomes a kept one, its zip not sent again
        CloudSync.Plan p = CloudSync.plan(r, id, odin, last);
        check(p.action == CloudSync.Action.UPLOAD, "closed: the live save is settled");
        CloudSync.State s = CloudSync.upload(r, id, odin, p.cloud.hash, "Odin", "x", wo);
        check(s.zip.equals(l.zip) && !CloudSync.cloud(r, id).live && history(r, id).contains(l.zip), "the same zip, now a kept save");
        check(CloudSync.liveZips(r, "saves/" + id).isEmpty() && zips(r, id).contains(l.zip), "no longer named live, still there");
        last = s.hash; odin.log.clear();
        check(CloudSync.plan(r, id, odin, last).action == CloudSync.Action.NOTHING, "then nothing to do");

        // the game closes with a newer save than the last live one: a regular upload, the live zip gone
        odin.put("s", "a"); l = live(r, id, odin, last, "Odin");
        odin.put("s", "b");
        p = CloudSync.plan(r, id, odin, last);
        check(p.action == CloudSync.Action.UPLOAD, "this device's own live save is no conflict");
        s = CloudSync.upload(r, id, odin, p.cloud.hash, "Odin", "x", wo);
        check(!zips(r, id).contains(l.zip) && !history(r, id).contains(l.zip) && zips(r, id).contains(s.zip), "the live zip goes, the closing save is kept");
        last = s.hash; odin.log.clear();

        // gone back to the save of before (the Save timeline) after a live one: that one is the device's newest
        odin.put("s", "c"); live(r, id, odin, last, "Odin");
        odin.put("s", "b");
        check(odin.hash().equals(last) && CloudSync.plan(r, id, odin, last).action == CloudSync.Action.UPLOAD, "back to the earlier save: it goes up");

        // the game left open here, played on from the live save on the Thor: no question, and the Odin's live save is kept when the Thor's closes over it
        odin.put("s", "d"); l = live(r, id, odin, last, "Odin");
        p = CloudSync.plan(r, id, thor, null);
        check(p.action == CloudSync.Action.DOWNLOAD, "the Thor gets the live save");
        CloudSync.download(r, id, p.cloud, thor, wt);
        check(thor.text("s").equals("d") && CloudSync.plan(r, id, thor, p.cloud.hash).action == CloudSync.Action.NOTHING, "the live save on the Thor");
        thor.put("s", "e");
        CloudSync.State t = CloudSync.upload(r, id, thor, p.cloud.hash, "Thor", "x", wt);
        check(zips(r, id).contains(l.zip) && history(r, id).contains(l.zip), "another device's live save stays in the history");
        check(CloudSync.plan(r, id, odin, last).action == CloudSync.Action.DOWNLOAD, "the Odin, unchanged since its live save, downloads the Thor's");
        odin.put("s", "f");
        check(CloudSync.plan(r, id, odin, last).action == CloudSync.Action.CONFLICT, "played on here too: asked");
        final String ol = last;
        java.util.Set<String> before = zips(r, id);
        fails("a live save over another device's", io(() -> live(r, id, odin, ol, "Odin")));
        check(CloudSync.cloud(r, id).hash.equals(t.hash) && zips(r, id).equals(before), "nothing changed on the server");

        // stopped between the zip and the state: the leftover never counts as a kept save, and goes with the next one
        odin.log.clear();
        CloudSync.download(r, id, CloudSync.cloud(r, id), odin, wo);
        last = t.hash;
        String stray = CloudSync.stamp(System.currentTimeMillis() + 5000) + "-abcdefabcdef.zip";
        r.write("saves/" + id + "/" + CloudSync.LIVE, (CloudSync.LIVE_HEAD + "\n" + stray + "\n").getBytes(StandardCharsets.UTF_8));
        r.write("saves/" + id + "/" + stray, "half".getBytes(StandardCharsets.UTF_8));
        for (CloudSync.Version v : CloudSync.versions(r, id)) check(!v.zip.equals(stray), "a leftover is not listed");
        odin.put("s", "g"); live(r, id, odin, last, "Odin");
        check(!zips(r, id).contains(stray), "the leftover goes");
        // killed after the state, before the note that it was sent: still known as this device's
        CloudSync.LiveLog cut = new CloudSync.LiveLog(new File(root, "cut/live"));
        cut.trying(odin.hash());
        check(cut.made(odin.hash()) && cut.last("x", odin.hash()).equals(odin.hash()) && "x".equals(cut.last("x", "y")), "a save tried and not confirmed");
    }

    static void roundTrip(CloudSync.Remote r, File root) throws Exception {
        playTime(r);
        livePlay(r, root);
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

        // the history: each upload with its device, newest first; an older one restored here and uploaded as the cloud's newest
        List<CloudSync.Version> vs = CloudSync.versions(r, id);
        check(vs.size() >= 4 && vs.get(0).zip.equals(CloudSync.cloud(r, id).zip) && vs.get(0).device.equals("Odin 3"), "versions: newest first, with its device");
        CloudSync.Version kalm = null;
        for (CloudSync.Version v : vs) if (v.hash.equals(s2.hash)) kalm = v;
        check(kalm != null && kalm.device.equals("PC") && kalm.zipSha.matches("[0-9a-f]{64}"), "the PC's upload is in the history");
        final CloudSync.Version old = kalm;
        String now = CloudSync.cloud(r, id).hash;
        fails("a restore decided on an old cloud state", io(() -> CloudSync.restoreVersion(r, id, old, odin, s1.hash, "Odin 3", "x", wo)));
        CloudSync.State back = CloudSync.restoreVersion(r, id, old, odin, now, "Odin 3", "x", wo);
        check(odin.text("save00.ff7").equals("kalm") && back.hash.equals(s2.hash) && CloudSync.cloud(r, id).hash.equals(s2.hash), "the old save is here and the cloud's newest");
        boolean replacedKept = false;
        for (CloudSync.Version v : CloudSync.versions(r, id)) if (v.hash.equals(now)) replacedKept = true;
        check(replacedKept && CloudSync.versions(r, id).get(0).hash.equals(s2.hash), "the save it replaced stays in the history, the restored one newest");
        CloudSync.State cur = CloudSync.cloud(r, id);

        // a damaged zip on the server is refused and the save left as it was
        String keep = pc.text("save00.ff7");
        CloudSync.State bad = CloudSync.cloud(r, id);
        r.write("saves/" + id + "/" + bad.zip, "not a zip".getBytes(StandardCharsets.UTF_8));
        fails("a zip that does not match its SHA-256", io(() -> CloudSync.download(r, id, bad, pc, wp)));
        check(pc.text("save00.ff7").equals(keep), "the save untouched after a refused download");
    }

    /** The password login: the host key still checked first, a wrong password refused in words, the right one doing the whole round trip */
    static final class Time implements CloudSync.Played {
        long ms; Time(long ms) { this.ms = ms; }
        @Override public long ms() { return ms; }
        @Override public void raise(long v) { if (v > ms) ms = v; }
    }

    /** Both sides end on the greater total, whichever device comes first; a damaged file on the server spreads nothing */
    static void playTime(CloudSync.Remote r) throws IOException {
        String id = "0100000000aa0000", path = "saves/0100000000AA0000/" + CloudSync.PLAYED;
        Time odin = new Time(0), thor = new Time(5_000);
        check(CloudSync.playTime(r, id, odin, "Odin") == 0 && r.read(path) == null, "never played anywhere: nothing written");
        odin.ms = 9_000;
        check(CloudSync.playTime(r, id, odin, "Odin\t3") == 9_000 && odin.ms == 9_000, "first total goes up");
        check(CloudSync.playTime(r, id, thor, "Thor") == 9_000 && thor.ms == 9_000, "the lesser device takes the greater");
        thor.ms += 2_000;
        CloudSync.playTime(r, id, thor, "Thor"); CloudSync.playTime(r, id, odin, "Odin");
        check(odin.ms == 11_000 && thor.ms == 11_000, "played on, then back");
        Time fresh = new Time(0);
        CloudSync.playTime(r, id, fresh, "Poco");
        check(fresh.ms == 11_000, "a device that never played it");
        for (String bad : new String[] {"", "junk", CloudSync.PLAYED_HEAD + "\nms\t99999999999999999\n", CloudSync.PLAYED_HEAD + "\nms\t-4\n", CloudSync.PLAYED_HEAD + "\nms\tx\n"}) {
            r.write(path, bad.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            CloudSync.playTime(r, id, odin, "Odin");
            check(odin.ms == 11_000 && CloudSync.parsePlayed(r.read(path)) == 11_000, "a damaged total is written again: " + bad);
        }
        check(CloudSync.cloud(r, id) == null && CloudSync.versions(r, id).isEmpty(), "a play time alone is no save");
    }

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
