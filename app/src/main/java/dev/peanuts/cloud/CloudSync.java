package dev.peanuts.cloud;
// zn51: new file. Cloud saves: what to do with a game's save and a copy of it on a server, and the doing. No Android classes: CloudSyncJvmTest runs it.

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

/**
 * A game's cloud save is a folder &lt;base&gt;/saves/&lt;title ID&gt;/ on the server holding {@link #STATE} (which save is the cloud's: its hash, its zip, when,
 * from which device, and the hash it was made from), {@link #HISTORY} (one line per upload: zip, time, device, hashes) and the zips,
 * &lt;yyyyMMdd-HHmmss&gt;-&lt;hash&gt;.zip (UTC), never overwritten. Which zips stay: {@link #keep}.
 * <p>
 * The device remembers the hash of the save it last synced (uploaded or downloaded). Which side changed since then decides ({@link #decide}): one side alone
 * changed, its save goes to the other; both changed, the player chooses (two saves played apart); nothing changed, nothing happens. File times are never
 * compared: a copy or another device's clock changes them, the hashes do not.
 * <p>
 * A save made while the game runs goes up too ({@link #live}), as the cloud's current save only: the state says live, {@link #LIVE} names its zip, HISTORY gets no
 * line and nothing is trimmed, so no kept zip gives way to it. The next one replaces it. The upload once the game has closed makes it a kept save (the same
 * save) or replaces it. {@link LiveLog} is this device's memory of the live saves it sent.
 * <p>
 * {@link #PLAYED} beside them holds the game's total play time ({@link #playTime}): the greatest any device reported.
 * <p>
 * A write is a new zip first, then the state written beside it as a temporary file and renamed over the old one (posix-rename on OpenSSH: atomic), so a
 * reader sees the old save or the new one, never a state naming a zip that is not there.
 */
public final class CloudSync {
    private CloudSync() {}

    static final String STATE = "state.tsv", HISTORY = "history.tsv", HEAD = "# peanuts zn51 cloud save 1", HISTORY_HEAD = "# peanuts zn51 cloud save history 1", LIVE = "live.tsv", LIVE_HEAD = "# peanuts zn51 cloud live saves 1", PLAYED = "playtime.tsv", PLAYED_HEAD = "# peanuts zn51 play time 1";
    /** No total above this is believed (20 years): a damaged number must not spread to every device */
    static final long PLAYED_MAX = 20L * 365 * 86_400_000L;
    /** Zips kept on the server: the newest KEEP, then the newest of each of the last DAYS days, then the newest of each month (keep) */
    static final int KEEP = 10, DAYS = 30;
    /** What keep keeps, in words */
    public static final String KEPT = "The server keeps the last " + KEEP + " saves, the newest of each day for " + DAYS + " days, and the newest of each month.";
    static final String ZIP = "[0-9]{8}-[0-9]{6}-[0-9a-f]{12}\\.zip";

    /** The server: paths are relative to the cloud folder's base (SftpRemote: the login's home, then the folder set in Settings) */
    public interface Remote {
        /** The file's bytes; null when it is not there */
        byte[] read(String path) throws IOException;
        /** to's bytes into path (its folders made as needed); an existing path is replaced atomically */
        void write(String path, File from) throws IOException;
        void write(String path, byte[] data) throws IOException;
        void get(String path, File to) throws IOException;
        /** The names in a folder; empty when it is not there */
        List<String> list(String dir) throws IOException;
        void delete(String path) throws IOException;
    }

    /** The device's save: SaveStore through dev.peanuts.app.CloudSaveStore.Files on the device, plain folders in the JVM test */
    public interface Local {
        /** null when there is no save */
        String hash() throws IOException;
        long time();
        void pack(File zip) throws IOException;
        void restore(File zip) throws IOException;
        /** The live saves this device sent and has not settled since; null: it sends none */
        default LiveLog live() { return null; }
    }

    /** What the server holds for a game: STATE's lines */
    public static final class State {
        public String hash = "", zip = "", zipSha = "", device = "", parent = "", app = "";
        public long time, bytes;
        /** Sent while the game ran: not a kept save */
        public boolean live;

        byte[] bytes() {
            StringBuilder s = new StringBuilder(HEAD).append('\n');
            put(s, "hash", hash); put(s, "zip", zip); put(s, "zip_sha256", zipSha); put(s, "bytes", Long.toString(bytes));
            put(s, "time", Long.toString(time)); put(s, "time_utc", utc(time)); put(s, "device", device); put(s, "parent", parent); put(s, "app", app);
            if (live) put(s, "live", "1");
            return s.toString().getBytes(StandardCharsets.UTF_8);
        }

        private static void put(StringBuilder s, String k, String v) { s.append(k).append('\t').append(v.replaceAll("[\\t\\n\\r]", " ")).append('\n'); }

        static State parse(byte[] b) throws IOException {
            String[] lines = new String(b, StandardCharsets.UTF_8).split("\n");
            if (lines.length == 0 || !lines[0].trim().equals(HEAD)) throw new IOException("the cloud save's " + STATE + " is not one this app wrote");
            Map<String, String> m = new LinkedHashMap<>();
            for (int i = 1; i < lines.length; i++) {
                int t = lines[i].indexOf('\t');
                if (t > 0) m.put(lines[i].substring(0, t), lines[i].substring(t + 1).trim());
            }
            State s = new State();
            s.hash = m.getOrDefault("hash", ""); s.zip = m.getOrDefault("zip", ""); s.zipSha = m.getOrDefault("zip_sha256", "");
            s.device = m.getOrDefault("device", ""); s.parent = m.getOrDefault("parent", ""); s.app = m.getOrDefault("app", "");
            s.live = m.getOrDefault("live", "").equals("1");
            try { s.time = Long.parseLong(m.getOrDefault("time", "0")); s.bytes = Long.parseLong(m.getOrDefault("bytes", "0")); }
            catch (NumberFormatException e) { throw new IOException("the cloud save's " + STATE + " is damaged"); }
            if (!s.hash.matches("[0-9a-f]{64}") || !s.zipSha.matches("[0-9a-f]{64}") || !s.zip.matches(ZIP))
                throw new IOException("the cloud save's " + STATE + " is damaged");
            return s;
        }
    }

    public enum Action {
        /** The same save on both sides, or no save on either */
        NOTHING,
        /** The server has none: this device's save goes up */
        FIRST_UPLOAD,
        /** Only this device's save changed */
        UPLOAD,
        /** Only the server's save changed (or this device has none) */
        DOWNLOAD,
        /** Both changed since they last matched, or they never matched here and differ: the player chooses */
        CONFLICT
    }

    public static final class Plan {
        public final Action action;
        public final State cloud;   // null when the server has none
        public final String local;   // null when this device has no save

        Plan(Action action, State cloud, String local) { this.action = action; this.cloud = cloud; this.local = local; }
    }

    /** last: the hash this device last synced, null when it never did */
    public static Action decide(String local, String cloud, String last) {
        if (cloud == null) return local == null ? Action.NOTHING : Action.FIRST_UPLOAD;
        if (local == null) return Action.DOWNLOAD;
        if (local.equals(cloud)) return Action.NOTHING;
        boolean localChanged = last == null || !local.equals(last), cloudChanged = last == null || !cloud.equals(last);
        if (localChanged && cloudChanged) return Action.CONFLICT;
        return localChanged ? Action.UPLOAD : Action.DOWNLOAD;
    }

    static String dir(String titleId) { return "saves/" + titleId.toUpperCase(Locale.ROOT); }

    /** The server's state for the game; null when it has none */
    public static State cloud(Remote r, String titleId) throws IOException {
        byte[] b = r.read(dir(titleId) + "/" + STATE);
        return b == null ? null : State.parse(b);
    }

    public static Plan plan(Remote r, String titleId, Local l, String last) throws IOException {
        State c = cloud(r, titleId);
        String h = l.hash();
        return new Plan(decide(h, c, last, l.live()), c, h);
    }

    /** decide, knowing the live saves this device sent: its own live save in the cloud is no other device's change, and becomes a kept one (UPLOAD: upload settles it) */
    public static Action decide(String local, State cloud, String last, LiveLog log) {
        if (log == null || cloud == null) return decide(local, cloud == null ? null : cloud.hash, last);
        if (local != null && local.equals(cloud.hash) && cloud.live && log.made(cloud.hash)) return Action.UPLOAD;
        return decide(local, cloud.hash, log.last(last, cloud.hash));
    }

    /**
     * The live saves this device sent since its last regular sync: one file, because the game's process sends them and the app's process syncs after it, and
     * neither sees the other's preferences in time. A hash is noted before its state is written (try) and after (sent), so a process killed in between
     * leaves no upload of this device's unknown to it.
     */
    public static final class LiveLog {
        private final File f;
        public LiveLog(File f) { this.f = f; }

        private List<String[]> lines() {
            List<String[]> out = new ArrayList<>();
            if (!f.isFile()) return out;
            try {
                for (String l : new String(java.nio.file.Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8).split("\n")) {
                    String[] x = l.split("\t");
                    if (x.length == 2 && x[1].matches("[0-9a-f]{64}")) out.add(x);
                }
            } catch (IOException e) { /* as empty: the player is asked at worst */ }
            return out;
        }

        private void add(String what, String hash) throws IOException {
            File d = f.getParentFile();
            if (!d.isDirectory() && !d.mkdirs()) throw new IOException("cannot make " + d);
            java.nio.file.Files.write(f.toPath(), (what + '\t' + hash + '\n').getBytes(StandardCharsets.UTF_8), java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
        }

        void trying(String hash) throws IOException { add("try", hash); }
        void sent(String hash) throws IOException { add("sent", hash); }
        public boolean any() { return !lines().isEmpty(); }
        public boolean made(String hash) { for (String[] x : lines()) if (x[1].equals(hash)) return true; return false; }

        /** The save this device last had in step with the cloud: the cloud's when it is one of these, else the last one sent, else last */
        public String last(String last, String cloud) {
            if (made(cloud)) return cloud;
            for (String[] x : lines()) if (x[0].equals("sent")) last = x[1];
            return last;
        }

        /** A regular sync came after them */
        public void clear() { if (f.exists() && !f.delete()) f.deleteOnExit(); }
    }

    /**
     * A save made while the game runs (hash, already packed in zip) becomes the cloud's current save and nothing else: no line in HISTORY, no zip trimmed but
     * the live ones before it. Refused (Changed) when the cloud's save is not the one this device last had: another device played, and the player is asked at
     * the next regular sync. Returns null when the cloud has this save already
     */
    public static State live(Remote r, String titleId, String hash, File zip, String last, LiveLog log, String device, String app) throws IOException {
        String d = dir(titleId);
        State now = cloud(r, titleId);
        if (now != null && now.hash.equals(hash)) return null;
        String expected = now == null ? null : now.hash;
        if (now != null && !now.hash.equals(log.last(last, now.hash))) throw new Changed();
        State s = new State();
        s.live = true;
        s.hash = hash; s.time = System.currentTimeMillis(); s.bytes = zip.length(); s.zipSha = sha256(zip);
        s.zip = stamp(s.time) + "-" + hash.substring(0, 12) + ".zip";
        s.device = device; s.parent = expected == null ? "" : expected; s.app = app;
        java.util.Set<String> old = liveZips(r, d), all = new java.util.LinkedHashSet<>(old);
        if (r.list(d).contains(s.zip)) throw new IOException("the server has a zip of that name already");   // a kept one of this very second: never written over
        all.add(s.zip);
        liveZips(r, d, all);   // named live before it is there: one left by a stopped upload never counts as a kept save
        r.write(d + "/" + s.zip, zip);
        State again = cloud(r, titleId);   // the zip took its time: another device may have uploaded meanwhile
        if (expected == null ? again != null : again == null || !expected.equals(again.hash) || !now.zip.equals(again.zip) || now.live != again.live) {
            r.delete(d + "/" + s.zip);
            throw new Changed();
        }
        log.trying(hash);
        r.write(d + "/" + STATE, s.bytes());
        log.sent(hash);
        // a live save another device sent and this one took over (downloaded, played on) stays, as in upload
        if (now != null && now.live && !log.made(now.hash)) { old.remove(now.zip); liveZips(r, d, plus(old, s.zip)); history(r, d, now); }
        for (String z : old) r.delete(d + "/" + z);
        liveZips(r, d, plus(new java.util.LinkedHashSet<>(), s.zip));
        return s;
    }

    private static java.util.Set<String> plus(java.util.Set<String> s, String z) {
        java.util.Set<String> out = new java.util.LinkedHashSet<>(s);
        out.add(z);
        return out;
    }

    /** The zips LIVE names */
    static java.util.Set<String> liveZips(Remote r, String d) throws IOException {
        java.util.Set<String> out = new java.util.LinkedHashSet<>();
        byte[] b = r.read(d + "/" + LIVE);
        if (b != null) for (String l : new String(b, StandardCharsets.UTF_8).split("\n")) if (l.trim().matches(ZIP)) out.add(l.trim());
        return out;
    }

    private static void liveZips(Remote r, String d, java.util.Set<String> zips) throws IOException {
        StringBuilder s = new StringBuilder(LIVE_HEAD).append('\n');
        for (String z : zips) s.append(z).append('\n');
        r.write(d + "/" + LIVE, s.toString().getBytes(StandardCharsets.UTF_8));
    }

    /** The live zips go once a regular save is the cloud's; keep: this one becomes a kept save instead (its line in HISTORY) */
    private static void settle(Remote r, String d, State keep) throws IOException {
        java.util.Set<String> z = liveZips(r, d);
        if (keep != null) {
            if (z.remove(keep.zip)) liveZips(r, d, z);   // off the list first: a stop here leaves it kept, never deleted
            history(r, d, keep);
        }
        if (z.isEmpty()) return;
        for (String x : z) r.delete(d + "/" + x);
        liveZips(r, d, new java.util.LinkedHashSet<>());
    }

    /**
     * This device's save goes up as the cloud's. expected: the cloud hash the caller decided on (null: the server had none); when the server's has changed
     * since, nothing is written and an IOException says so (another device uploaded in between). Returns the new state.
     */
    public static State upload(Remote r, String titleId, Local l, String expected, String device, String app, File work) throws IOException {
        return upload(r, titleId, l, expected, device, app, work, false);
    }

    /** keepLive: a live save of this device's that is replaced stays in the history (another device's always does) */
    private static State upload(Remote r, String titleId, Local l, String expected, String device, String app, File work, boolean keepLive) throws IOException {
        String d = dir(titleId);
        if (!work.isDirectory() && !work.mkdirs()) throw new IOException("cannot make " + work);
        File zip = new File(work, "up.zip");
        try {
            String hash = l.hash();
            if (hash == null) throw new IOException("there is no save to upload");
            State now = cloud(r, titleId);
            if (now != null && now.live && now.hash.equals(hash) && now.hash.equals(expected)) {   // the save sent while playing is the one the game closed with: its zip is there already
                settle(r, d, now);
                now.live = false;
                r.write(d + "/" + STATE, now.bytes());
                trim(r, d, now.zip);
                return now;
            }
            l.pack(zip);
            if (!hash.equals(l.hash())) throw new IOException("the save changed while it was packed: try again");
            now = cloud(r, titleId);
            String nowHash = now == null ? null : now.hash;
            if (expected == null ? nowHash != null : !expected.equals(nowHash)) throw new Changed();
            State s = new State();
            s.hash = hash; s.time = System.currentTimeMillis(); s.bytes = zip.length(); s.zipSha = sha256(zip);
            s.zip = stamp(s.time) + "-" + hash.substring(0, 12) + ".zip";
            s.device = device; s.parent = nowHash == null ? "" : nowHash; s.app = app;
            r.write(d + "/" + s.zip, zip);
            r.write(d + "/" + STATE, s.bytes());
            boolean stays = now != null && now.live && (keepLive || l.live() == null || !l.live().made(now.hash));
            settle(r, d, stays ? now : null);
            history(r, d, s);
            trim(r, d, s.zip);
            return s;
        } finally {
            if (zip.exists() && !zip.delete()) zip.deleteOnExit();
        }
    }

    /** The cloud's save becomes this device's: its zip fetched, checked against the state's SHA-256, then restored (the device's save backed up first) */
    public static void download(Remote r, String titleId, State s, Local l, File work) throws IOException {
        if (!work.isDirectory() && !work.mkdirs()) throw new IOException("cannot make " + work);
        File zip = new File(work, "down.zip");
        try {
            r.get(dir(titleId) + "/" + s.zip, zip);
            if (!s.zipSha.equals(sha256(zip))) throw new IOException("the cloud save's zip does not match its SHA-256: nothing was restored");
            l.restore(zip);
            String got = l.hash();
            if (!s.hash.equals(got)) throw new IOException("the restored save does not match the cloud save's hash");
        } finally {
            if (zip.exists() && !zip.delete()) zip.deleteOnExit();
        }
    }

    /** The device's total play time of the game, in milliseconds */
    public interface Played {
        long ms();
        /** ms becomes the total when the device's is less */
        void raise(long ms) throws IOException;
    }

    /**
     * The game's total play time on both sides becomes the greater of the two. It is not a sum: a device's total already holds what it got from the server,
     * so time played on two devices without a sync in between counts once, as the longer of them. Returns the total
     */
    public static long playTime(Remote r, String titleId, Played p, String device) throws IOException {
        String path = dir(titleId) + "/" + PLAYED;
        long here = p.ms(), there = parsePlayed(r.read(path));
        if (there > here) p.raise(there);
        else if (here > there && here <= PLAYED_MAX) r.write(path, (PLAYED_HEAD + "\nms\t" + here + "\ndevice\t" + device.replaceAll("[\\t\\n\\r]", " ") + "\n").getBytes(StandardCharsets.UTF_8));
        return Math.max(here, there);
    }

    /** 0 for a file that is not there or damaged (the next device with a total writes it again) */
    static long parsePlayed(byte[] b) {
        if (b == null) return 0;
        String[] l = new String(b, StandardCharsets.UTF_8).split("\n");
        if (!l[0].trim().equals(PLAYED_HEAD)) return 0;
        for (String s : l) if (s.startsWith("ms\t")) try {
            long ms = Long.parseLong(s.substring(3).trim());
            return ms < 0 || ms > PLAYED_MAX ? 0 : ms;
        } catch (NumberFormatException e) { return 0; }
        return 0;
    }

    /** The server's state changed since it was read: another device uploaded */
    public static final class Changed extends IOException {
        Changed() { super("the cloud save changed meanwhile (another device uploaded): nothing was uploaded"); }
    }

    /** One line more in HISTORY (read, appended, written whole: one writer at a time is the rule here, as for STATE); a damaged history starts again */
    static void history(Remote r, String d, State s) throws IOException {
        byte[] old = r.read(d + "/" + HISTORY);
        StringBuilder b = new StringBuilder();
        String prev = old == null ? "" : new String(old, StandardCharsets.UTF_8);
        if (prev.startsWith(HISTORY_HEAD)) b.append(prev); else b.append(HISTORY_HEAD).append('\n');
        if (b.charAt(b.length() - 1) != '\n') b.append('\n');
        b.append(s.zip).append('\t').append(s.time).append('\t').append(s.device.replaceAll("[\\t\\n\\r]", " ")).append('\t').append(s.hash)
                .append('\t').append(s.zipSha).append('\t').append(s.bytes).append('\n');
        r.write(d + "/" + HISTORY, b.toString().getBytes(StandardCharsets.UTF_8));
    }

    /** A save the server still has: its zip, and what HISTORY says of it (device "" and hashes "" for a zip without a line, as before history.tsv) */
    public static final class Version {
        public final String zip, device, hash, zipSha;
        public final long time, bytes;
        /** The cloud's current save, sent while the game ran: the next save replaces it */
        public final boolean live;

        Version(String zip, long time, String device, String hash, String zipSha, long bytes) { this(zip, time, device, hash, zipSha, bytes, false); }

        Version(String zip, long time, String device, String hash, String zipSha, long bytes, boolean live) {
            this.live = live;
            this.zip = zip; this.time = time; this.device = device; this.hash = hash; this.zipSha = zipSha; this.bytes = bytes;
        }
    }

    /** The game's saves on the server, newest first */
    public static List<Version> versions(Remote r, String titleId) throws IOException {
        String d = dir(titleId);
        Map<String, String[]> lines = new LinkedHashMap<>();
        byte[] h = r.read(d + "/" + HISTORY);
        if (h != null) for (String l : new String(h, StandardCharsets.UTF_8).split("\n")) {
            String[] f = l.split("\t", -1);
            if (f.length >= 6 && f[0].matches(ZIP)) lines.put(f[0], f);
        }
        List<String> zips = new ArrayList<>();
        java.util.Set<String> live = liveZips(r, d);
        State now = live.isEmpty() ? null : cloud(r, titleId);
        for (String n : r.list(d)) if (n.matches(ZIP) && !live.contains(n)) zips.add(n);
        Collections.sort(zips, Collections.reverseOrder());
        List<Version> out = new ArrayList<>();
        if (now != null && live.contains(now.zip)) out.add(new Version(now.zip, now.time, now.device, now.hash, now.zipSha, now.bytes, true));
        for (String z : zips) {
            String[] f = lines.get(z);
            long t = stampTime(z);
            if (f == null) { out.add(new Version(z, t, "", "", "", 0)); continue; }
            long time, bytes;
            try { time = Long.parseLong(f[1]); bytes = Long.parseLong(f[5]); } catch (NumberFormatException e) { time = t; bytes = 0; }
            out.add(new Version(z, time, f[2], f[3].matches("[0-9a-f]{64}") ? f[3] : "", f[4].matches("[0-9a-f]{64}") ? f[4] : "", bytes));
        }
        out.sort((x, y) -> x.time != y.time ? Long.compare(y.time, x.time) : y.zip.compareTo(x.zip));   // HISTORY's milliseconds: two uploads in one second keep their order
        return out;
    }

    /**
     * An older save becomes this device's and the cloud's: its zip fetched (checked against its SHA-256 when HISTORY has it), restored here (this device's save
     * backed up first), then uploaded as the cloud's newest, so both sides hold it and the save it replaced stays in the history. expected: the cloud's hash
     * now (an upload in between refuses, as upload does)
     */
    public static State restoreVersion(Remote r, String titleId, Version v, Local l, String expected, String device, String app, File work) throws IOException {
        if (!work.isDirectory() && !work.mkdirs()) throw new IOException("cannot make " + work);
        File zip = new File(work, "old.zip");
        try {
            r.get(dir(titleId) + "/" + v.zip, zip);
            if (!v.zipSha.isEmpty() && !v.zipSha.equals(sha256(zip))) throw new IOException("that save's zip does not match its SHA-256: nothing was restored");
            l.restore(zip);
            if (!v.hash.isEmpty() && !v.hash.equals(l.hash())) throw new IOException("the restored save does not match that version's hash");
        } finally {
            if (zip.exists() && !zip.delete()) zip.deleteOnExit();
        }
        return upload(r, titleId, l, expected, device, app, work, true);
    }

    /**
     * Which zips stay, by their UTC stamps: the newest KEEP; the newest of each of the last DAYS days (counted from the newest zip, so a device whose clock
     * is wrong cannot empty the history); the newest of each month, for good; and the current one always. A save broken and uploaded many times in an
     * afternoon so pushes out only the newest KEEP: yesterday's and last month's stay.
     */
    static java.util.Set<String> keep(List<String> zips, String current) {
        List<String> z = new ArrayList<>(zips);
        Collections.sort(z, Collections.reverseOrder());
        java.util.Set<String> keep = new java.util.HashSet<>();
        if (current != null) keep.add(current);
        for (int i = 0; i < z.size() && i < KEEP; i++) keep.add(z.get(i));
        if (z.isEmpty()) return keep;
        long newest = stampTime(z.get(0));
        java.util.Set<String> days = new java.util.HashSet<>(), months = new java.util.HashSet<>();
        for (String n : z) {   // newest first: the first of each day and month is its newest
            String day = n.substring(0, 8), month = n.substring(0, 6);
            if (newest - stampTime(n) <= DAYS * 86_400_000L && days.add(day)) keep.add(n);
            if (months.add(month)) keep.add(n);
        }
        return keep;
    }

    /** Deletes the zips keep does not keep (a temporary file of a write that stopped stays: another device may be writing it now) */
    static void trim(Remote r, String d, String current) throws IOException {
        List<String> zips = new ArrayList<>();
        for (String n : r.list(d)) if (n.matches(ZIP)) zips.add(n);
        java.util.Set<String> k = keep(zips, current);
        for (String n : zips) if (!k.contains(n)) r.delete(d + "/" + n);
    }

    static long stampTime(String zip) {
        try {
            SimpleDateFormat f = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT);
            f.setTimeZone(TimeZone.getTimeZone("UTC"));
            return f.parse(zip.substring(0, 15)).getTime();
        } catch (Exception e) {
            return 0;
        }
    }

    static String stamp(long t) {
        SimpleDateFormat f = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return f.format(new Date(t));
    }

    static String utc(long t) {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.ROOT);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return f.format(new Date(t));
    }

    static String sha256(File f) throws IOException {
        MessageDigest h;
        try { h = MessageDigest.getInstance("SHA-256"); } catch (NoSuchAlgorithmException e) { throw new IOException(e); }
        try (InputStream in = new FileInputStream(f)) {
            byte[] b = new byte[1 << 16];
            for (int n; (n = in.read(b)) > 0; ) h.update(b, 0, n);
        }
        StringBuilder s = new StringBuilder();
        for (byte x : h.digest()) s.append(String.format(Locale.ROOT, "%02x", x & 0xff));
        return s.toString();
    }
}
