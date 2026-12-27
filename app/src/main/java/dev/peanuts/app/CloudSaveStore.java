package dev.peanuts.app;
// zn51: new file. The save side of cloud saves (dev.peanuts.cloud): it lives in this package because SaveStore, SaveZip, Folders and Game are package-private.

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;
import java.util.Map;

/**
 * A game's save as cloud saves see it: one hash for the whole save (main and device parts, every file's path, size and SHA-256: SaveStore's manifest), a
 * verified .zip of it (SaveStore.backup, then SaveZip.write: the same zip as Back up saves exports) and a restore from such a zip (SaveZip.unpack, then
 * SaveStore.restore: the save there is backed up first into the game's backups folder, where Restore saves… lists it, and the swap is the journaled one).
 * No Android classes: CloudSyncJvmTest drives it; CloudSaveFind finds a game's save and backups folder on the device.
 */
public final class CloudSaveStore {
    private CloudSaveStore() {}

    /** A save and where its backups go */
    public static final class Files {
        public final File save, backups;

        public Files(File save, File backups) { this.save = save; this.backups = backups; }

        /** SHA-256 over the save's manifest (main/… and device/…); null when the save holds no file */
        public String hash() throws IOException {
            if (!SaveStore.hasFiles(save) && !SaveStore.hasFiles(SaveStore.device(save))) return null;
            SaveStore.Manifest m = SaveStore.scanParts(SaveStore.parts(save));
            if (m.files == 0) return null;
            return hashOf(m);
        }

        /** The newest file time in the save, 0 when it has none: what the conflict question shows for this device */
        public long time() {
            long t = 0;
            for (File p : SaveStore.parts(save).values()) t = Math.max(t, newest(p));
            return t;
        }

        /** A game (or a backup or restore of its save) holds the save's lock */
        public boolean inUse() { return SaveStore.inUse(save); }

        /** The Save timeline's copy of a running game's save, for CloudSyncJvmTest */
        public File backupForTest(File to) throws IOException { return SaveStore.backupRunning(save, to, "t-guard").dir; }

        /** A verified backup of the save made in work/, written as one .zip to zip, then work/ emptied */
        public void pack(File work, File zip) throws IOException {
            SaveStore.deleteTree(work);
            try {
                SaveStore.Backup b = SaveStore.backup(save, work, "cloud");
                try (OutputStream o = new FileOutputStream(zip)) { SaveZip.write(b.dir, o); }
                try (InputStream in = new FileInputStream(zip)) {   // read back and checked against the manifest, as Back up saves does
                    String why = SaveZip.check(in, b.dir);
                    if (why != null) throw new IOException("the cloud save zip did not check: " + why);
                }
            } finally {
                SaveStore.deleteTree(work);
            }
        }

        /** The save becomes the zip's: unpacked into work/ (zip slip refused), checked against its manifest, the save there backed up first, then swapped in */
        public void restore(File zip, File work) throws IOException {
            SaveStore.deleteTree(work);
            try {
                try (InputStream in = new FileInputStream(zip)) { SaveZip.unpack(in, work); }
                File from = SaveZip.importRoot(work);
                if (!save.isDirectory() && !save.mkdirs()) throw new IOException("cannot make " + save);
                SaveStore.restore(from, save, backups, new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new java.util.Date()) + "-cloud");
            } finally {
                SaveStore.deleteTree(work);
            }
        }
    }

    private static String hashOf(SaveStore.Manifest m) {
        MessageDigest h = sha();
        for (Map.Entry<String, String> e : m.entries.entrySet()) h.update((e.getValue() + '\t' + e.getKey() + '\n').getBytes(StandardCharsets.UTF_8));
        return hex(h.digest());
    }

    /** A finished backup (SaveStore.backupRunning's, made while the game ran) as one checked .zip; returns the hash Files.hash gave the save it copied. The backup is only read */
    public static String packBackup(File backup, File zip) throws IOException {
        SaveStore.Manifest m = SaveStore.readManifest(new File(backup.getParentFile(), backup.getName() + SaveStore.MANIFEST));
        if (m.files == 0) throw new IOException("the copy of the save is empty");
        try (OutputStream o = new FileOutputStream(zip)) { SaveZip.write(backup, o); }
        try (InputStream in = new FileInputStream(zip)) {
            String why = SaveZip.check(in, backup);
            if (why != null) throw new IOException("the cloud save zip did not check: " + why);
        }
        return hashOf(m);
    }

    private static long newest(File f) {
        if (f.isFile()) return f.lastModified();
        long t = 0;
        File[] l = f.listFiles();
        if (l != null) for (File x : l) t = Math.max(t, newest(x));
        return t;
    }

    static MessageDigest sha() {
        try { return MessageDigest.getInstance("SHA-256"); } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    static String hex(byte[] b) {
        StringBuilder s = new StringBuilder();
        for (byte x : b) s.append(String.format(Locale.ROOT, "%02x", x & 0xff));
        return s.toString();
    }
}
