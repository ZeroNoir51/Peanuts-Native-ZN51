package dev.peanuts.ftp;

import java.io.BufferedReader;
import java.io.Closeable;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.RandomAccessFile;
import java.io.Writer;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A small FTP server (RFC 959, with RFC 2428 EPSV and RFC 3659 SIZE, MDTM, REST and MLSD) for moving files between a PC and the device's storage over the home
 * network: Home's FTP button (FtpService) starts it on the folder Settings › Library › FTP root names. Plain Java, no Android: FtpServerJvmTest runs it on the
 * JVM against a real client socket.
 * <ul>
 * <li>One user and its password, checked in constant time; three wrong passwords close the connection, each after a second's wait.</li>
 * <li>Only clients on the local network: loopback, private IPv4 (10/8, 172.16/12, 192.168/16), link-local, CGNAT 100.64/10 (VPNs such as Tailscale) and IPv6
 *     unique-local and link-local addresses. Anyone else is refused before the greeting.</li>
 * <li>Every path stays inside the root: ".." cannot climb above it, and a link that leads out of it is refused (the canonical path must stay under the
 *     root's).</li>
 * <li>Passive data connections only (PASV, EPSV), and only from the control connection's own address. Active mode (PORT, EPRT) is refused, so the server
 *     never connects out.</li>
 * <li>At most {@link #MAX_CLIENTS} clients at a time; a control connection idle for ten minutes is closed.</li>
 * </ul>
 * FTP is not encrypted: the password and the files cross the network in clear text, which is why the server is for the home network only and off until
 * Home's button turns it on.
 */
public final class FtpServer implements Closeable {
    public static final int MAX_CLIENTS = 4;
    static final int IDLE_MS = 10 * 60 * 1000, DATA_ACCEPT_MS = 30 * 1000, MAX_TRIES = 3, BUF = 64 * 1024;

    /** What the server tells its owner (FtpService's notification): called on the server's threads */
    public interface Listener {
        default void clients(int count) {}
        default void log(String line) {}
    }

    private final File root;
    private final String rootCanon, user;
    private final byte[] passHash;
    private final Listener listener;
    private final ServerSocket server;
    private final AtomicInteger clients = new AtomicInteger();
    private final List<Socket> open = new ArrayList<>();
    private volatile boolean closed;

    /** Binds port (0: any free one) on every interface and starts taking clients; root must be a folder */
    public FtpServer(File root, String user, String password, int port, Listener listener) throws IOException {
        if (!root.isDirectory()) throw new IOException(root + " is not a folder");
        this.root = root.getCanonicalFile();
        this.rootCanon = this.root.getPath();
        this.user = user;
        this.passHash = sha256(password);
        this.listener = listener != null ? listener : new Listener() {};
        server = new ServerSocket();
        server.setReuseAddress(true);
        server.bind(new InetSocketAddress(port), 8);
        Thread t = new Thread(this::acceptLoop, "ftp-accept");
        t.setDaemon(true);
        t.start();
    }

    public int port() { return server.getLocalPort(); }

    public File root() { return root; }

    public int clients() { return clients.get(); }

    /** Stops taking clients and closes every connection */
    @Override public void close() {
        closed = true;
        try { server.close(); } catch (IOException ignored) {}
        synchronized (open) {
            for (Socket s : open) try { s.close(); } catch (IOException ignored) {}
            open.clear();
        }
    }

    /** Whether an address is on the local network (see the class doc) */
    public static boolean local(InetAddress a) {
        if (a.isLoopbackAddress() || a.isSiteLocalAddress() || a.isLinkLocalAddress()) return true;
        byte[] b = a.getAddress();
        if (a instanceof Inet4Address) return (b[0] & 0xFF) == 100 && (b[1] & 0xC0) == 64;   // 100.64/10
        if (a instanceof Inet6Address) return (b[0] & 0xFE) == 0xFC;   // fc00::/7
        return false;
    }

    private void acceptLoop() {
        while (!closed) {
            Socket s;
            try { s = server.accept(); } catch (IOException e) { if (!closed) listener.log("accept: " + e.getMessage()); return; }
            if (!local(s.getInetAddress())) {
                listener.log("refused " + s.getInetAddress().getHostAddress() + ": not on the local network");
                quietClose(s);
                continue;
            }
            if (clients.incrementAndGet() > MAX_CLIENTS) {
                clients.decrementAndGet();
                try { s.getOutputStream().write("421 Too many connections.\r\n".getBytes(StandardCharsets.US_ASCII)); } catch (IOException ignored) {}
                quietClose(s);
                continue;
            }
            synchronized (open) { open.add(s); }
            listener.clients(clients.get());
            Thread t = new Thread(() -> {
                try { new Session(s).run(); }
                catch (IOException e) { listener.log("session " + s.getInetAddress().getHostAddress() + ": " + e.getMessage()); }
                finally {
                    quietClose(s);
                    synchronized (open) { open.remove(s); }
                    listener.clients(clients.decrementAndGet());
                }
            }, "ftp-client");
            t.setDaemon(true);
            t.start();
        }
    }

    static void quietClose(Closeable c) { if (c != null) try { c.close(); } catch (IOException ignored) {} }

    static byte[] sha256(String s) {
        try { return MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)); }
        catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    // ---- paths ----

    /** A client path (absolute, or relative to cwd) as a clean virtual path: "/" and names, no ".", no "..", never above "/" */
    static String virtual(String cwd, String arg) {
        String p = arg == null || arg.isEmpty() ? cwd : arg.startsWith("/") ? arg : cwd + "/" + arg;
        List<String> parts = new ArrayList<>();
        for (String s : p.replace('\\', '/').split("/")) {
            if (s.isEmpty() || s.equals(".")) continue;
            if (s.equals("..")) { if (!parts.isEmpty()) parts.remove(parts.size() - 1); continue; }
            parts.add(s);
        }
        return "/" + String.join("/", parts);
    }

    /** The file a virtual path names, or null when it would lead out of the root (a link) */
    File file(String virtualPath) {
        File f = virtualPath.equals("/") ? root : new File(root, virtualPath.substring(1));
        try {
            String c = f.getCanonicalPath();
            if (c.equals(rootCanon) || c.startsWith(rootCanon.endsWith(File.separator) ? rootCanon : rootCanon + File.separator)) return f;
        } catch (IOException ignored) {}
        return null;
    }

    // ---- one client ----

    private final class Session {
        private final Socket control;
        private final BufferedReader in;
        private final Writer out;
        private String cwd = "/", pendingUser, renameFrom;
        private boolean loggedIn;
        private int tries;
        private long restart;
        private ServerSocket passive;

        Session(Socket s) throws IOException {
            control = s;
            control.setSoTimeout(IDLE_MS);
            in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
            out = new OutputStreamWriter(s.getOutputStream(), StandardCharsets.UTF_8);
        }

        void reply(String line) throws IOException {
            out.write(line);
            out.write("\r\n");
            out.flush();
        }

        void run() throws IOException {
            reply("220 Peanuts FTP ready.");
            try {
                String line;
                while (!closed && (line = in.readLine()) != null) {
                    int sp = line.indexOf(' ');
                    String cmd = (sp < 0 ? line : line.substring(0, sp)).toUpperCase(Locale.ROOT);
                    String arg = sp < 0 ? "" : line.substring(sp + 1);
                    if (!command(cmd, arg)) return;
                }
            } catch (SocketTimeoutException e) {
                reply("421 Idle too long, closing.");
            } finally {
                quietClose(passive);
            }
        }

        /** One command; false closes the connection */
        boolean command(String cmd, String arg) throws IOException {
            switch (cmd) {
                case "USER": pendingUser = arg; loggedIn = false; reply("331 Password, please."); return true;
                case "PASS": return pass(arg);
                case "QUIT": reply("221 Bye."); return false;
                case "NOOP": reply("200 OK."); return true;
                case "SYST": reply("215 UNIX Type: L8"); return true;
                case "FEAT": reply("211-Features:\r\n EPSV\r\n MDTM\r\n MLSD\r\n MLST type*;size*;modify*;\r\n PASV\r\n REST STREAM\r\n SIZE\r\n UTF8\r\n211 End"); return true;
                case "OPTS": reply(arg.toUpperCase(Locale.ROOT).startsWith("UTF8") ? "200 UTF-8 always." : "501 Unknown option."); return true;
                default: break;
            }
            if (!loggedIn) { reply("530 Log in first."); return true; }
            switch (cmd) {
                case "PWD": case "XPWD": reply("257 \"" + cwd.replace("\"", "\"\"") + "\" is the current folder."); break;
                case "CWD": case "XCWD": cwd(arg); break;
                case "CDUP": case "XCUP": cwd(".."); break;
                case "TYPE": reply("200 Type set."); break;   // binary either way: files are sent as they are
                case "MODE": reply(arg.equalsIgnoreCase("S") ? "200 Stream mode." : "504 Only stream mode."); break;
                case "STRU": reply(arg.equalsIgnoreCase("F") ? "200 File structure." : "504 Only file structure."); break;
                case "PASV": pasv(false); break;
                case "EPSV": pasv(true); break;
                case "PORT": case "EPRT": reply("502 Active mode is off: use passive mode."); break;
                case "LIST": list(arg, 0); break;
                case "NLST": list(arg, 1); break;
                case "MLSD": list(arg, 2); break;
                case "MLST": mlst(arg); break;
                case "SIZE": size(arg); break;
                case "MDTM": mdtm(arg); break;
                case "REST": rest(arg); break;
                case "RETR": retr(arg); break;
                case "STOR": stor(arg, false); break;
                case "APPE": stor(arg, true); break;
                case "DELE": dele(arg); break;
                case "MKD": case "XMKD": mkd(arg); break;
                case "RMD": case "XRMD": rmd(arg); break;
                case "RNFR": rnfr(arg); break;
                case "RNTO": rnto(arg); break;
                case "ABOR": reply("226 Nothing to abort."); break;
                case "ALLO": reply("202 No need."); break;
                default: reply("502 Not implemented."); break;
            }
            return true;
        }

        boolean pass(String arg) throws IOException {
            boolean ok = pendingUser != null && pendingUser.equals(user) & MessageDigest.isEqual(sha256(arg), passHash);
            if (ok) {
                loggedIn = true;
                tries = 0;
                listener.log("login from " + control.getInetAddress().getHostAddress());
                reply("230 Logged in.");
                return true;
            }
            listener.log("wrong password from " + control.getInetAddress().getHostAddress());
            try { Thread.sleep(1000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            if (++tries >= MAX_TRIES) { reply("421 Too many wrong passwords."); return false; }
            reply("530 Wrong user or password.");
            return true;
        }

        /** The file of a command's argument, or null after replying 550 */
        File target(String arg) throws IOException {
            File f = file(virtual(cwd, arg));
            if (f == null) reply("550 Outside the FTP root.");
            return f;
        }

        void cwd(String arg) throws IOException {
            String v = virtual(cwd, arg);
            File f = file(v);
            if (f == null || !f.isDirectory()) { reply("550 No such folder."); return; }
            cwd = v;
            reply("250 Now in \"" + v + "\".");
        }

        void pasv(boolean extended) throws IOException {
            quietClose(passive);
            InetAddress local = control.getLocalAddress();
            passive = new ServerSocket();
            passive.bind(new InetSocketAddress(local, 0), 1);
            passive.setSoTimeout(DATA_ACCEPT_MS);
            int p = passive.getLocalPort();
            if (extended) { reply("229 Entering Extended Passive Mode (|||" + p + "|)"); return; }
            if (!(local instanceof Inet4Address)) { reply("522 Use EPSV on IPv6."); return; }
            byte[] b = local.getAddress();
            reply("227 Entering Passive Mode (" + (b[0] & 0xFF) + "," + (b[1] & 0xFF) + "," + (b[2] & 0xFF) + "," + (b[3] & 0xFF) + "," + (p >> 8) + "," + (p & 0xFF) + ")");
        }

        /** The data connection, from the control connection's own address only; null after replying */
        Socket data() throws IOException {
            if (passive == null) { reply("425 Use PASV or EPSV first."); return null; }
            ServerSocket ps = passive;
            passive = null;
            try {
                while (true) {
                    Socket s = ps.accept();
                    if (s.getInetAddress().equals(control.getInetAddress())) { s.setSoTimeout(IDLE_MS); return s; }
                    listener.log("data connection from another address refused: " + s.getInetAddress().getHostAddress());
                    quietClose(s);
                }
            } catch (SocketTimeoutException e) {
                reply("425 No data connection came.");
                return null;
            } finally {
                quietClose(ps);
            }
        }

        void list(String arg, int form) throws IOException {
            String a = arg;
            while (a.startsWith("-")) { int sp = a.indexOf(' '); a = sp < 0 ? "" : a.substring(sp + 1).trim(); }   // "LIST -la": options are ignored
            File f = target(a);
            if (f == null) return;
            if (!f.exists()) { reply("550 No such file or folder."); return; }
            File[] items = f.isDirectory() ? f.listFiles() : new File[] {f};
            if (items == null) { reply("550 Cannot read this folder."); return; }
            Arrays.sort(items, (x, y) -> x.getName().compareToIgnoreCase(y.getName()));
            Socket s = data();
            if (s == null) return;
            reply("150 Here it comes.");
            try (Writer w = new OutputStreamWriter(s.getOutputStream(), StandardCharsets.UTF_8)) {
                for (File i : items) {
                    if (file(virtual(cwd, (a.isEmpty() ? "" : a + "/") + i.getName())) == null && f.isDirectory()) continue;   // a link out of the root is not listed
                    w.write(form == 1 ? i.getName() : form == 2 ? facts(i) + " " + i.getName() : unixLine(i));
                    w.write("\r\n");
                }
            } finally {
                quietClose(s);
            }
            reply("226 Done.");
        }

        void mlst(String arg) throws IOException {
            File f = target(arg);
            if (f == null) return;
            if (!f.exists()) { reply("550 No such file or folder."); return; }
            reply("250-Listing\r\n " + facts(f) + " " + virtual(cwd, arg) + "\r\n250 End");
        }

        void size(String arg) throws IOException {
            File f = target(arg);
            if (f == null) return;
            if (!f.isFile()) { reply("550 No such file."); return; }
            reply("213 " + f.length());
        }

        void mdtm(String arg) throws IOException {
            File f = target(arg);
            if (f == null) return;
            if (!f.exists()) { reply("550 No such file."); return; }
            reply("213 " + stamp(f.lastModified()));
        }

        void rest(String arg) throws IOException {
            try { restart = Long.parseLong(arg.trim()); } catch (NumberFormatException e) { reply("501 Not a number."); return; }
            if (restart < 0) { restart = 0; reply("501 Not a number."); return; }
            reply("350 Next transfer starts at " + restart + ".");
        }

        void retr(String arg) throws IOException {
            long from = restart;
            restart = 0;
            File f = target(arg);
            if (f == null) return;
            if (!f.isFile()) { reply("550 No such file."); return; }
            if (!f.canRead()) { reply("550 Cannot read this file."); return; }
            Socket s = data();
            if (s == null) return;
            reply("150 Sending " + f.getName() + ".");
            boolean ok = false;
            try (InputStream i = new FileInputStream(f); OutputStream o = s.getOutputStream()) {
                if (from > 0) { long skipped = 0; while (skipped < from) { long n = i.skip(from - skipped); if (n <= 0) break; skipped += n; } }
                copy(i, o);
                ok = true;
            } catch (IOException e) {
                listener.log("send " + f.getName() + ": " + e.getMessage());
            } finally {
                quietClose(s);
            }
            reply(ok ? "226 Sent." : "426 The transfer broke off.");
        }

        void stor(String arg, boolean append) throws IOException {
            long from = restart;
            restart = 0;
            if (arg.isEmpty()) { reply("501 Which file?"); return; }
            File f = target(arg);
            if (f == null) return;
            if (f.isDirectory()) { reply("550 A folder has that name."); return; }
            File dir = f.getAbsoluteFile().getParentFile();
            if (dir == null || !dir.isDirectory()) { reply("550 No such folder."); return; }
            Socket s = data();
            if (s == null) return;
            reply("150 Receiving " + f.getName() + ".");
            boolean ok = false;
            try (InputStream i = s.getInputStream()) {
                if (from > 0 && !append) {
                    try (RandomAccessFile r = new RandomAccessFile(f, "rw")) {
                        r.setLength(Math.min(from, r.length()));
                        r.seek(r.length());
                        byte[] b = new byte[BUF];
                        for (int n; (n = i.read(b)) > 0; ) r.write(b, 0, n);
                    }
                } else {
                    try (OutputStream o = new FileOutputStream(f, append)) { copy(i, o); }
                }
                ok = true;
            } catch (IOException e) {
                listener.log("receive " + f.getName() + ": " + e.getMessage());
            } finally {
                quietClose(s);
            }
            reply(ok ? "226 Received." : "426 The transfer broke off.");
        }

        void dele(String arg) throws IOException {
            File f = target(arg);
            if (f == null) return;
            if (!f.isFile()) { reply("550 No such file."); return; }
            reply(f.delete() ? "250 Deleted." : "550 Not deleted.");
        }

        void mkd(String arg) throws IOException {
            String v = virtual(cwd, arg);
            File f = file(v);
            if (f == null) { reply("550 Outside the FTP root."); return; }
            if (f.exists()) { reply("550 It is there already."); return; }
            reply(f.mkdir() ? "257 \"" + v.replace("\"", "\"\"") + "\" made." : "550 Not made.");
        }

        void rmd(String arg) throws IOException {
            String v = virtual(cwd, arg);
            File f = file(v);
            if (f == null || v.equals("/")) { reply("550 Not that one."); return; }
            if (!f.isDirectory()) { reply("550 No such folder."); return; }
            reply(f.delete() ? "250 Removed." : "550 Not removed: is it empty?");
        }

        void rnfr(String arg) throws IOException {
            String v = virtual(cwd, arg);
            File f = file(v);
            if (f == null || v.equals("/") || !f.exists()) { renameFrom = null; reply("550 No such file or folder."); return; }
            renameFrom = v;
            reply("350 Now the new name.");
        }

        void rnto(String arg) throws IOException {
            String from = renameFrom;
            renameFrom = null;
            if (from == null) { reply("503 RNFR first."); return; }
            File a = file(from), b = file(virtual(cwd, arg));
            if (a == null || b == null) { reply("550 Outside the FTP root."); return; }
            if (b.exists()) { reply("550 That name is taken."); return; }
            reply(a.renameTo(b) ? "250 Renamed." : "550 Not renamed.");
        }
    }

    static void copy(InputStream i, OutputStream o) throws IOException {
        byte[] b = new byte[BUF];
        for (int n; (n = i.read(b)) > 0; ) o.write(b, 0, n);
        o.flush();
    }

    static String stamp(long ms) {
        SimpleDateFormat f = new SimpleDateFormat("yyyyMMddHHmmss", Locale.ROOT);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return f.format(new Date(ms));
    }

    /** MLSD/MLST facts */
    static String facts(File f) {
        return "type=" + (f.isDirectory() ? "dir" : "file") + ";size=" + (f.isDirectory() ? 0 : f.length()) + ";modify=" + stamp(f.lastModified()) + ";";
    }

    /** A line of "ls -l", which every client reads */
    static String unixLine(File f) {
        long t = f.lastModified();
        boolean recent = Math.abs(System.currentTimeMillis() - t) < 180L * 24 * 3600 * 1000;
        SimpleDateFormat d = new SimpleDateFormat(recent ? "MMM dd HH:mm" : "MMM dd  yyyy", Locale.ENGLISH);
        d.setTimeZone(TimeZone.getTimeZone("UTC"));
        return String.format(Locale.ROOT, "%s 1 owner group %13d %s %s", f.isDirectory() ? "drwxr-xr-x" : "-rw-r--r--",
                f.isDirectory() ? 0 : f.length(), d.format(new Date(t)), f.getName());
    }
}
