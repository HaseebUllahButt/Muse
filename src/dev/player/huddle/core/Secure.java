package dev.player.huddle.core;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.spec.X509EncodedKeySpec;

import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Locks every link between phones. Both sides make a fresh key pair (EC P-256), agree on a
 * shared secret, and then each direction is sealed with AES-256-GCM. A changed or replayed
 * byte breaks the link. The 4-digit code is the same on both phones only if nobody sits
 * in the middle.
 */
final class Secure {
    private static final int MAGIC = 0x48444c31;   // "HDL1"
    private static final int MAX_FRAME = 64 * 1024;

    final InputStream in;
    final OutputStream out;
    final int code;
    final byte[] binding;

    private Secure(InputStream in, OutputStream out, int code, byte[] binding) { this.binding = binding; this.in = in; this.out = out; this.code = code; }

    static Secure handshake(InputStream rawIn, OutputStream rawOut, boolean server, byte[] inviteKey) throws IOException {
        try {
            KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
            g.initialize(256);
            KeyPair kp = g.generateKeyPair();
            byte[] mine = kp.getPublic().getEncoded();
            DataOutputStream o = new DataOutputStream(rawOut);
            o.writeInt(MAGIC);
            o.writeShort(mine.length);
            o.write(mine);
            o.flush();
            DataInputStream i = new DataInputStream(rawIn);
            if (i.readInt() != MAGIC) throw new IOException("not a Huddle link");
            int n = i.readUnsignedShort();
            if (n < 32 || n > 512) throw new IOException("bad key");
            byte[] theirs = new byte[n];
            i.readFully(theirs);
            PublicKey pk = KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(theirs));
            KeyAgreement ka = KeyAgreement.getInstance("ECDH");
            ka.init(kp.getPrivate());
            ka.doPhase(pk, true);
            byte[] secret = ka.generateSecret();
            byte[] client = server ? theirs : mine, srv = server ? mine : theirs;
            byte[] base = sha(secret, client, srv, "huddle-1".getBytes());
            // Bind a relayed connection to the secret in the invite fragment.
            if (inviteKey != null) base = sha(base, inviteKey);
            byte[] c2s = sha(base, "c2s".getBytes()), s2c = sha(base, "s2c".getBytes());
            int code = ((base[0] & 0xff) << 16 | (base[1] & 0xff) << 8 | (base[2] & 0xff)) % 10000;
            return new Secure(new OpenIn(rawIn, server ? c2s : s2c), new SealOut(rawOut, server ? s2c : c2s), code, sha(base, "resume".getBytes()));
        } catch (GeneralSecurityException e) {
            throw new IOException("lock failed", e);
        }
    }

    private static byte[] sha(byte[]... parts) throws GeneralSecurityException {
        MessageDigest d = MessageDigest.getInstance("SHA-256");
        for (byte[] p : parts) { d.update(intBytes(p.length)); d.update(p); }
        return d.digest();
    }

    private static byte[] intBytes(int v) { return new byte[] { (byte) (v >>> 24), (byte) (v >>> 16), (byte) (v >>> 8), (byte) v }; }

    private static byte[] nonce(long counter) {
        byte[] n = new byte[12];
        for (int i = 0; i < 8; i++) n[4 + i] = (byte) (counter >>> (56 - 8 * i));
        return n;
    }

    /** Collects bytes and sends them as one sealed frame on flush (or when the frame is full). */
    private static final class SealOut extends OutputStream {
        private final DataOutputStream raw;
        private final SecretKeySpec key;
        private final Cipher cipher;
        private final byte[] buf = new byte[MAX_FRAME];
        private int len;
        private long counter;

        SealOut(OutputStream raw, byte[] k) throws GeneralSecurityException {
            this.raw = new DataOutputStream(raw);
            key = new SecretKeySpec(k, "AES");
            cipher = Cipher.getInstance("AES/GCM/NoPadding");
        }

        @Override public void write(int b) throws IOException {
            if (len == buf.length) seal();
            buf[len++] = (byte) b;
        }

        @Override public void write(byte[] b, int off, int n) throws IOException {
            while (n > 0) {
                if (len == buf.length) seal();
                int c = Math.min(n, buf.length - len);
                System.arraycopy(b, off, buf, len, c);
                len += c; off += c; n -= c;
            }
        }

        @Override public void flush() throws IOException { if (len > 0) seal(); raw.flush(); }

        @Override public void close() throws IOException { flush(); raw.close(); }

        private void seal() throws IOException {
            try {
                cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, nonce(counter++)));
                byte[] ct = cipher.doFinal(buf, 0, len);
                raw.writeInt(ct.length);
                raw.write(ct);
                len = 0;
            } catch (GeneralSecurityException e) { throw new IOException("seal failed", e); }
        }
    }

    /** Reads sealed frames and gives back the plain bytes. */
    private static final class OpenIn extends InputStream {
        private final DataInputStream raw;
        private final SecretKeySpec key;
        private final Cipher cipher;
        private byte[] buf = new byte[0];
        private int pos;
        private long counter;

        OpenIn(InputStream raw, byte[] k) throws GeneralSecurityException {
            this.raw = new DataInputStream(raw);
            key = new SecretKeySpec(k, "AES");
            cipher = Cipher.getInstance("AES/GCM/NoPadding");
        }

        private boolean fill() throws IOException {
            int n;
            try { n = raw.readInt(); } catch (EOFException e) { return false; }
            if (n < 16 || n > MAX_FRAME + 16) throw new IOException("bad frame");
            byte[] ct = new byte[n];
            raw.readFully(ct);
            try {
                cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, nonce(counter++)));
                buf = cipher.doFinal(ct);
            } catch (GeneralSecurityException e) { throw new IOException("link was changed on the way", e); }
            pos = 0;
            return true;
        }

        @Override public int read() throws IOException {
            while (pos >= buf.length) if (!fill()) return -1;
            return buf[pos++] & 0xff;
        }

        @Override public int read(byte[] b, int off, int n) throws IOException {
            if (n == 0) return 0;
            while (pos >= buf.length) if (!fill()) return -1;
            int c = Math.min(n, buf.length - pos);
            System.arraycopy(buf, pos, b, off, c);
            pos += c;
            return c;
        }

        @Override public int available() { return buf.length - pos; }
    }
}
