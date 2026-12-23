package dev.peanuts.ftp;

import java.io.File;
import java.net.InetAddress;

/**
 * peanuts/tests/test_ftp_server.py's harness: the path rules and the local-network rule checked here, then the server started on the folder args[0] with
 * user "peanuts" and password args[1], its port printed, until stdin closes; the Python test then drives it with ftplib, a real client.
 */
public final class FtpServerJvmTest {
    private static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }

    public static void main(String[] args) throws Exception {
        check(FtpServer.virtual("/", "a/b").equals("/a/b"), "relative");
        check(FtpServer.virtual("/a/b", "../../../..").equals("/"), "never above the root");
        check(FtpServer.virtual("/a", "/x/./y//z/..").equals("/x/y"), "dots and doubled slashes");
        check(FtpServer.virtual("/a", "..\\..\\etc").equals("/etc"), "backslashes are slashes, and stay in the root");
        check(FtpServer.virtual("/a", "").equals("/a"), "empty is the current folder");
        for (String ok : new String[] {"127.0.0.1", "10.1.2.3", "172.16.0.1", "172.31.255.255", "192.168.1.20", "169.254.1.1", "100.64.0.1", "100.127.1.1", "::1", "fe80::1", "fd12::1"})
            check(FtpServer.local(InetAddress.getByName(ok)), ok + " is local");
        for (String no : new String[] {"8.8.8.8", "172.32.0.1", "100.128.0.1", "100.63.0.1", "2001:db8::1", "1.1.1.1"})
            check(!FtpServer.local(InetAddress.getByName(no)), no + " is not local");
        System.out.println("RULES PASS");
        FtpServer s = new FtpServer(new File(args[0]), "peanuts", args[1], 0, new FtpServer.Listener() {
            @Override public void log(String line) { System.err.println("log: " + line); }
        });
        System.out.println("PORT " + s.port());
        System.out.flush();
        while (System.in.read() >= 0) { /* until the test closes stdin */ }
        s.close();
    }
}
