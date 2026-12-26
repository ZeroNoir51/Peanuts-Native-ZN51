package dev.peanuts.cloud;
// zn51: new file. The SSH login key of cloud saves as JSch sees it. No Android classes: on the device the private key is the Android Keystore's (CloudKey),
// which signs and never leaves it; the JVM test uses a key made in memory.

import com.jcraft.jsch.Identity;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.util.Base64;

/** An ecdsa-sha2-nistp256 identity: the public key's blob, OpenSSH's one-line form and SHA256 fingerprint, and signatures in SSH's form (RFC 5656 3.1.2) */
public final class EcIdentity implements Identity {
    static final String ALG = "ecdsa-sha2-nistp256";
    private final PrivateKey priv;
    private final ECPublicKey pub;
    private final String comment;

    public EcIdentity(PrivateKey priv, ECPublicKey pub, String comment) { this.priv = priv; this.pub = pub; this.comment = comment; }

    @Override public boolean setPassphrase(byte[] passphrase) { return true; }

    @Override public byte[] getPublicKeyBlob() {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        string(o, ALG.getBytes(StandardCharsets.US_ASCII));
        string(o, "nistp256".getBytes(StandardCharsets.US_ASCII));
        byte[] x = fixed(pub.getW().getAffineX()), y = fixed(pub.getW().getAffineY());
        byte[] q = new byte[65];
        q[0] = 4;
        System.arraycopy(x, 0, q, 1, 32);
        System.arraycopy(y, 0, q, 33, 32);
        string(o, q);
        return o.toByteArray();
    }

    @Override public byte[] getSignature(byte[] data) {
        try {
            Signature s = Signature.getInstance("SHA256withECDSA");
            s.initSign(priv);
            s.update(data);
            byte[] der = s.sign();
            BigInteger[] rs = der(der);
            ByteArrayOutputStream inner = new ByteArrayOutputStream();
            string(inner, rs[0].toByteArray());   // mpint: two's complement, big-endian, as BigInteger writes it
            string(inner, rs[1].toByteArray());
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            string(o, ALG.getBytes(StandardCharsets.US_ASCII));
            string(o, inner.toByteArray());
            return o.toByteArray();
        } catch (Exception e) {
            return null;   // JSch takes null as "this key cannot sign", and the login fails with its own message
        }
    }

    @Override public String getAlgName() { return ALG; }
    @Override public String getName() { return comment; }
    @Override public boolean isEncrypted() { return false; }
    @Override public void clear() {}

    /** The line for the server's ~/.ssh/authorized_keys */
    public String openSsh() { return ALG + " " + Base64.getEncoder().encodeToString(getPublicKeyBlob()) + " " + comment; }

    /** As ssh-keygen -l shows it: SHA256:… */
    public String fingerprint() { return fingerprint(getPublicKeyBlob()); }

    static String fingerprint(byte[] blob) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(blob);
            String b = Base64.getEncoder().encodeToString(d);
            while (b.endsWith("=")) b = b.substring(0, b.length() - 1);
            return "SHA256:" + b;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] fixed(BigInteger v) {
        byte[] b = v.toByteArray(), out = new byte[32];
        int n = Math.min(b.length, 32);
        System.arraycopy(b, b.length - n, out, 32 - n, n);
        return out;
    }

    private static void string(ByteArrayOutputStream o, byte[] b) {
        o.write(b.length >>> 24); o.write(b.length >>> 16); o.write(b.length >>> 8); o.write(b.length);
        o.write(b, 0, b.length);
    }

    /** r and s out of the DER SEQUENCE { INTEGER r, INTEGER s } that JCA signs into */
    static BigInteger[] der(byte[] d) {
        int i = 0;
        if (d[i++] != 0x30) throw new IllegalArgumentException("not a DER sequence");
        i += len(d, i)[1];
        BigInteger[] out = new BigInteger[2];
        for (int k = 0; k < 2; k++) {
            if (d[i++] != 0x02) throw new IllegalArgumentException("not a DER integer");
            int[] l = len(d, i);
            i += l[1];
            byte[] v = new byte[l[0]];
            System.arraycopy(d, i, v, 0, l[0]);
            i += l[0];
            out[k] = new BigInteger(v);
        }
        return out;
    }

    /** {length, bytes the length took} */
    private static int[] len(byte[] d, int i) {
        int b = d[i] & 0xff;
        if (b < 0x80) return new int[] {b, 1};
        int n = b & 0x7f, v = 0;
        for (int k = 1; k <= n; k++) v = (v << 8) | (d[i + k] & 0xff);
        return new int[] {v, n + 1};
    }
}
