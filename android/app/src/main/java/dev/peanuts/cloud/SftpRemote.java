package dev.peanuts.cloud;
// zn51: new file. Cloud saves on a server over SFTP (a seedbox's SSH login), with JSch (dm/third_party/jsch). No Android classes: the JVM test runs it
// against a local sshd.

import com.jcraft.jsch.ChannelSftp;
import com.jcraft.jsch.HostKey;
import com.jcraft.jsch.HostKeyRepository;
import com.jcraft.jsch.Identity;
import com.jcraft.jsch.JSch;
import com.jcraft.jsch.JSchException;
import com.jcraft.jsch.Session;
import com.jcraft.jsch.SftpException;
import com.jcraft.jsch.UIKeyboardInteractive;
import com.jcraft.jsch.UserInfo;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Vector;

/**
 * One SSH session with an SFTP channel, rooted at base (relative to the login's home unless it starts with /). The login is the key alone (publickey), or
 * the user's password (password, then keyboard-interactive), sent inside the encrypted SSH connection and only after the host key checked. The server's host key must be the pinned one: an unknown key fails with {@link UnknownHost} carrying the key the server
 * showed, which Settings shows as a fingerprint for the player to accept (the pin), and a key that differs from the pin fails the same way and is never
 * accepted silently.
 */
public final class SftpRemote implements CloudSync.Remote, AutoCloseable {
    static final int CONNECT_MS = 8000, IO_MS = 20000;
    private final Session session;
    private final ChannelSftp sftp;
    private final String base;

    /** The server's host key was not the pinned one (pinned null: none was pinned yet) */
    public static final class UnknownHost extends IOException {
        public final String key;   // the host key the server showed: its type, a space, its base64 blob
        public final boolean changed;

        UnknownHost(String key, boolean changed) {
            super(changed ? "the server's host key is not the one accepted before" : "the server's host key is not accepted yet");
            this.key = key;
            this.changed = changed;
        }

        public String fingerprint() { return fingerprintOf(key); }
    }

    /** The server refused the login (the password or the key): nothing retries it by itself, a server may lock out repeated failures */
    public static final class Refused extends IOException {
        Refused(String why, Throwable cause) { super(why, cause); }
    }

    /** A pinned host key ("type base64") as ssh-keygen -l shows it */
    public static String fingerprintOf(String key) {
        int sp = key == null ? -1 : key.indexOf(' ');
        return sp < 0 ? "" : EcIdentity.fingerprint(Base64.getDecoder().decode(key.substring(sp + 1).trim()));
    }

    public static SftpRemote open(String host, int port, String user, Identity id, String pinnedHostKey, String base) throws IOException {
        return open(host, port, user, id, null, pinnedHostKey, base);
    }

    /** password: log in with it instead of the key (id then unused, may be null) */
    public static SftpRemote open(String host, int port, String user, Identity id, String password, String pinnedHostKey, String base) throws IOException {
        JSch j = new JSch();
        Pin pin = new Pin(pinnedHostKey);
        j.setHostKeyRepository(pin);
        Session s = null;
        try {
            if (password == null) j.addIdentity(id, null);
            s = j.getSession(user, host, port);
            s.setConfig("StrictHostKeyChecking", "yes");
            if (password == null) {
                s.setConfig("PreferredAuthentications", "publickey");
                s.setConfig("PubkeyAcceptedAlgorithms", EcIdentity.ALG);
            } else {
                s.setConfig("PreferredAuthentications", "password,keyboard-interactive");
                s.setPassword(password);
            }
            s.setConfig("server_host_key", "ecdsa-sha2-nistp256,ecdsa-sha2-nistp384,ecdsa-sha2-nistp521,rsa-sha2-512,rsa-sha2-256");   // no ssh-ed25519: Android's JSch (the base classes) cannot check it
            s.setConfig("kex", "ecdh-sha2-nistp256,ecdh-sha2-nistp384,ecdh-sha2-nistp521,diffie-hellman-group16-sha512,diffie-hellman-group14-sha256");
            s.setUserInfo(new NoPrompt(password));
            s.setTimeout(IO_MS);
            s.connect(CONNECT_MS);
            ChannelSftp c = (ChannelSftp) s.openChannel("sftp");
            c.connect(CONNECT_MS);
            return new SftpRemote(s, c, base);
        } catch (JSchException e) {
            if (s != null) s.disconnect();
            if (pin.seen != null && pin.verdict != HostKeyRepository.OK) throw new UnknownHost(pin.seen, pin.verdict == HostKeyRepository.CHANGED);
            String m = e.getMessage() == null ? "" : e.getMessage();
            if (m.contains("Auth fail") || m.contains("Auth cancel") || m.contains("Too many authentication failures")) throw new Refused(words(e, password != null), e);
            throw new IOException(words(e, password != null), e);
        }
    }

    private SftpRemote(Session s, ChannelSftp c, String base) {
        session = s;
        sftp = c;
        String b = base == null ? "" : base.trim();
        while (b.endsWith("/") && b.length() > 1) b = b.substring(0, b.length() - 1);
        this.base = b;
    }

    private String p(String rel) { return base.isEmpty() ? rel : base + "/" + rel; }

    @Override public byte[] read(String path) throws IOException {
        try (InputStream in = sftp.get(p(path))) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            for (int n; (n = in.read(b)) > 0; ) o.write(b, 0, n);
            return o.toByteArray();
        } catch (SftpException e) {
            if (e.id == ChannelSftp.SSH_FX_NO_SUCH_FILE) return null;
            throw io("read " + path, e);
        }
    }

    @Override public void write(String path, File from) throws IOException {
        try (InputStream in = new FileInputStream(from)) { put(path, in); }
    }

    @Override public void write(String path, byte[] data) throws IOException { put(path, new ByteArrayInputStream(data)); }

    /** Into path.tmp-…, then renamed over path (OpenSSH's posix-rename: atomic, replacing it) */
    private void put(String path, InputStream in) throws IOException {
        String full = p(path), tmp = full + ".tmp-" + Long.toHexString(System.nanoTime());
        mkdirs(full.contains("/") ? full.substring(0, full.lastIndexOf('/')) : "");
        try {
            sftp.put(in, tmp, ChannelSftp.OVERWRITE);
            try { sftp.rename(tmp, full); }
            catch (SftpException e) {   // a server without posix-rename refuses a rename over a file: the old one goes first
                if (exists(full)) { sftp.rm(full); sftp.rename(tmp, full); } else throw e;
            }
        } catch (SftpException e) {
            try { sftp.rm(tmp); } catch (SftpException ignored) { }
            throw io("write " + path, e);
        }
    }

    @Override public void get(String path, File to) throws IOException {
        try (OutputStream o = new FileOutputStream(to)) { sftp.get(p(path), o); }
        catch (SftpException e) { throw io("read " + path, e); }
    }

    @Override public List<String> list(String dir) throws IOException {
        List<String> out = new ArrayList<>();
        try {
            @SuppressWarnings("unchecked") Vector<ChannelSftp.LsEntry> v = sftp.ls(p(dir));
            for (ChannelSftp.LsEntry e : v) if (!e.getFilename().equals(".") && !e.getFilename().equals("..")) out.add(e.getFilename());
        } catch (SftpException e) {
            if (e.id != ChannelSftp.SSH_FX_NO_SUCH_FILE) throw io("list " + dir, e);
        }
        return out;
    }

    @Override public void delete(String path) throws IOException {
        try { sftp.rm(p(path)); } catch (SftpException e) { if (e.id != ChannelSftp.SSH_FX_NO_SUCH_FILE) throw io("delete " + path, e); }
    }

    private boolean exists(String full) {
        try { sftp.stat(full); return true; } catch (SftpException e) { return false; }
    }

    private void mkdirs(String dir) throws IOException {
        if (dir.isEmpty() || exists(dir)) return;
        StringBuilder at = new StringBuilder(dir.startsWith("/") ? "/" : "");
        for (String part : dir.split("/")) {
            if (part.isEmpty()) continue;
            at.append(at.length() == 0 || at.charAt(at.length() - 1) == '/' ? "" : "/").append(part);
            String d = at.toString();
            if (!exists(d)) {
                try { sftp.mkdir(d); } catch (SftpException e) { if (!exists(d)) throw io("make the folder " + d, e); }
            }
        }
    }

    @Override public void close() {
        sftp.disconnect();
        session.disconnect();
    }

    private static IOException io(String what, SftpException e) {
        String why = e.id == ChannelSftp.SSH_FX_PERMISSION_DENIED ? "permission denied" : e.getMessage();
        return new IOException("the server could not " + what + ": " + why, e);
    }

    static String words(JSchException e, boolean password) {
        String m = e.getMessage() == null ? "" : e.getMessage();
        if (password && (m.contains("Auth fail") || m.contains("Auth cancel"))) return "the server refused the user or the password";
        if (m.contains("Auth fail") || m.contains("Auth cancel")) return "the server refused the key: add the public key from Settings › Cloud saves to ~/.ssh/authorized_keys on the server";
        if (m.contains("timeout") || m.contains("timed out")) return "the server did not answer in time";
        if (m.contains("UnknownHost") || m.contains("No address")) return "the server's name could not be found";
        if (m.contains("Connection refused")) return "the server refused the connection: check the port";
        if (m.contains("Algorithm negotiation fail")) return "the server and the app share no encryption method";
        return m.isEmpty() ? e.toString() : m;
    }

    /** One pinned key for whichever host the session goes to; remembers what the server showed */
    static final class Pin implements HostKeyRepository {
        final String pinned;
        String seen;
        int verdict = NOT_INCLUDED;

        Pin(String pinned) { this.pinned = pinned == null || pinned.trim().isEmpty() ? null : pinned.trim(); }

        @Override public int check(String host, byte[] key) {
            String type;
            try { type = new HostKey(host, key).getType(); } catch (JSchException e) { type = "unknown"; }
            seen = type + " " + Base64.getEncoder().encodeToString(key);
            verdict = pinned == null ? NOT_INCLUDED : pinned.equals(seen) ? OK : CHANGED;
            return verdict;
        }

        @Override public void add(HostKey hostkey, UserInfo ui) {}
        @Override public void remove(String host, String type) {}
        @Override public void remove(String host, String type, byte[] key) {}
        @Override public String getKnownHostsRepositoryID() { return "peanuts-zn51-cloud"; }
        @Override public HostKey[] getHostKey() { return new HostKey[0]; }
        @Override public HostKey[] getHostKey(String host, String type) { return new HostKey[0]; }
    }

    /** Never asks anyone: the password given (or none), no passphrase, and an unknown host key refused (StrictHostKeyChecking yes) */
    static final class NoPrompt implements UserInfo, UIKeyboardInteractive {
        private final String password;
        private boolean answered;

        NoPrompt(String password) { this.password = password; }

        @Override public String getPassphrase() { return null; }
        @Override public String getPassword() { return password; }
        @Override public boolean promptPassword(String message) { return false; }   // the session's password was tried once already: never again on this connection (fail2ban)

        /** keyboard-interactive: the password, once, for a single hidden prompt (a server that asks more, such as a second factor, is refused) */
        @Override public String[] promptKeyboardInteractive(String destination, String name, String instruction, String[] prompt, boolean[] echo) {
            if (password == null || answered || prompt.length != 1 || echo[0]) return null;
            answered = true;
            return new String[] {password};
        }
        @Override public boolean promptPassphrase(String message) { return false; }
        @Override public boolean promptYesNo(String message) { return false; }
        @Override public void showMessage(String message) {}
    }
}
