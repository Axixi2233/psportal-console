package cn.axi.psportal;

import android.content.Context;
import android.net.ssl.SSLSockets;
import android.os.Build;
import android.util.Log;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.Principal;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509ExtendedKeyManager;
import javax.net.ssl.X509TrustManager;

/**
 * Pure-Java Android 11+ ADB Wireless Debugging pairing client (TLS 1.3 + BoringSSL SPAKE2-Ed25519
 * + HKDF-SHA256 + AES-128-GCM). Zero third-party or native dependencies.
 */
final class AdbPairingClient {
    private static final String TAG = "PortalConsole";

    private static final byte PAIRING_VERSION = 1;
    private static final byte TYPE_SPAKE2_MSG = 0;
    private static final byte TYPE_PEER_INFO = 1;
    private static final byte PEER_INFO_RSA_PUB_KEY = 0;
    private static final int PEER_INFO_SIZE = 8192;

    // Exact AOSP pairing_auth.cpp constants (names include trailing NUL matching sizeof()).
    private static final String EXPORTED_KEY_LABEL = "adb-label\0";
    private static final int EXPORTED_KEY_SIZE = 64;
    private static final byte[] CLIENT_NAME = "adb pair client\0".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] SERVER_NAME = "adb pair server\0".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] HKDF_INFO = "adb pairing_auth aes-128-gcm key".getBytes(StandardCharsets.US_ASCII);

    private static final int CONNECT_TIMEOUT_MS = 4000;
    private static final int READ_TIMEOUT_MS = 8000;

    static final class PairingResult {
        final boolean ok;
        final String message;

        PairingResult(boolean ok, String message) {
            this.ok = ok;
            this.message = message;
        }
    }

    private AdbPairingClient() {
    }

    static PairingResult pair(Context context, int port, String pairingCode) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return new PairingResult(false, "无线调试配对码需要 Android 13 及以上系统");
        }
        if (port <= 0 || port > 65535) {
            return new PairingResult(false, "配对端口无效");
        }
        String code = pairingCode == null ? "" : pairingCode.trim();
        if (code.isEmpty()) {
            return new PairingResult(false, "请输入 6 位配对码");
        }

        try {
            LocalAdbKeyStore ks = LocalAdbKeyStore.loadOrCreate(context);
            try (Socket raw = new Socket()) {
                raw.connect(new InetSocketAddress("127.0.0.1", port), CONNECT_TIMEOUT_MS);
                raw.setSoTimeout(READ_TIMEOUT_MS);

                SSLContext sslContext = createSslContext(ks);
                try (SSLSocket ssl = (SSLSocket) sslContext.getSocketFactory()
                        .createSocket(raw, "127.0.0.1", port, true)) {
                    ssl.setSoTimeout(READ_TIMEOUT_MS);
                    ssl.setEnabledProtocols(new String[]{"TLSv1.3"});
                    ssl.startHandshake();

                    byte[] exportedKey = SSLSockets.exportKeyingMaterial(
                            ssl, EXPORTED_KEY_LABEL, null, EXPORTED_KEY_SIZE);
                    if (exportedKey == null || exportedKey.length != EXPORTED_KEY_SIZE) {
                        return new PairingResult(false, "TLS 密钥导出失败");
                    }

                    byte[] codeBytes = code.getBytes(StandardCharsets.UTF_8);
                    byte[] password = new byte[codeBytes.length + exportedKey.length];
                    System.arraycopy(codeBytes, 0, password, 0, codeBytes.length);
                    System.arraycopy(exportedKey, 0, password, codeBytes.length, exportedKey.length);

                    Spake25519 spake = new Spake25519(CLIENT_NAME, SERVER_NAME);
                    byte[] ourMsg = spake.generateMessage(password);

                    OutputStream out = ssl.getOutputStream();
                    DataInputStream in = new DataInputStream(ssl.getInputStream());

                    writePairingPacket(out, TYPE_SPAKE2_MSG, ourMsg);
                    byte[] theirMsg = readPairingPacket(in, TYPE_SPAKE2_MSG);
                    if (theirMsg.length != 32) {
                        return new PairingResult(false, "配对握手数据长度异常");
                    }

                    byte[] sharedMaterial = spake.processMessage(theirMsg);
                    byte[] aesKey = hkdfSha256(sharedMaterial, HKDF_INFO, 16);

                    byte[] peerInfoPlain = new byte[PEER_INFO_SIZE];
                    peerInfoPlain[0] = PEER_INFO_RSA_PUB_KEY;
                    byte[] pubBytes = (ks.adbPublicKey + "\0").getBytes(StandardCharsets.UTF_8);
                    int copyLen = Math.min(pubBytes.length, PEER_INFO_SIZE - 1);
                    System.arraycopy(pubBytes, 0, peerInfoPlain, 1, copyLen);

                    byte[] encryptedPeerInfo = aesGcmEncrypt(aesKey, 0L, peerInfoPlain);
                    writePairingPacket(out, TYPE_PEER_INFO, encryptedPeerInfo);

                    byte[] theirEncryptedPeerInfo = readPairingPacket(in, TYPE_PEER_INFO);
                    // Decrypting and verifying the GCM authentication tag proves both sides derived
                    // the exact same key from the 6-digit pairing code.
                    aesGcmDecrypt(aesKey, 0L, theirEncryptedPeerInfo);

                    Log.i(TAG, "ADB wireless pairing succeeded on port " + port);
                    return new PairingResult(true, "无线调试配对成功");
                }
            }
        } catch (javax.crypto.AEADBadTagException e) {
            Log.w(TAG, "ADB pairing failed: bad pairing code (GCM tag mismatch)");
            return new PairingResult(false, "配对码错误或已过期，请重新核对");
        } catch (IOException e) {
            Log.w(TAG, "ADB pairing I/O error on port " + port, e);
            return new PairingResult(false, "无法连接配对端口 " + port + "，请确认系统配对弹窗仍处于打开状态");
        } catch (Exception e) {
            Log.w(TAG, "ADB pairing failed", e);
            return new PairingResult(false, "配对失败：" + e.getMessage());
        }
    }

    private static void writePairingPacket(OutputStream out, byte type, byte[] payload) throws IOException {
        ByteBuffer hdr = ByteBuffer.allocate(6).order(ByteOrder.BIG_ENDIAN);
        hdr.put(PAIRING_VERSION);
        hdr.put(type);
        hdr.putInt(payload.length);
        out.write(hdr.array());
        out.write(payload);
        out.flush();
    }

    private static byte[] readPairingPacket(DataInputStream in, byte expectedType) throws IOException {
        byte[] hdrBytes = new byte[6];
        in.readFully(hdrBytes);
        ByteBuffer hdr = ByteBuffer.wrap(hdrBytes).order(ByteOrder.BIG_ENDIAN);
        byte version = hdr.get();
        byte type = hdr.get();
        int len = hdr.getInt();
        if (version != PAIRING_VERSION) {
            throw new IOException("不支持的配对协议版本: " + version);
        }
        if (type != expectedType) {
            throw new IOException("配对包类型不匹配: " + type);
        }
        if (len < 0 || len > 16384) {
            throw new IOException("配对包长度异常: " + len);
        }
        byte[] payload = new byte[len];
        in.readFully(payload);
        return payload;
    }

    private static byte[] hkdfSha256(byte[] ikm, byte[] info, int outLen) throws Exception {
        Mac hmac = Mac.getInstance("HmacSHA256");
        // Extract with zero salt (32 bytes)
        hmac.init(new SecretKeySpec(new byte[32], "HmacSHA256"));
        byte[] prk = hmac.doFinal(ikm);

        // Expand (single block since outLen <= 32)
        hmac.init(new SecretKeySpec(prk, "HmacSHA256"));
        hmac.update(info);
        hmac.update((byte) 1);
        byte[] t1 = hmac.doFinal();
        return Arrays.copyOf(t1, outLen);
    }

    private static byte[] makeNonce(long seq) {
        byte[] nonce = new byte[12];
        ByteBuffer.wrap(nonce).order(ByteOrder.LITTLE_ENDIAN).putLong(seq);
        return nonce;
    }

    private static byte[] aesGcmEncrypt(byte[] key, long seq, byte[] plain) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, makeNonce(seq)));
        return cipher.doFinal(plain);
    }

    private static byte[] aesGcmDecrypt(byte[] key, long seq, byte[] cipherText) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, makeNonce(seq)));
        return cipher.doFinal(cipherText);
    }

    private static SSLContext createSslContext(final LocalAdbKeyStore ks) throws Exception {
        KeyManager km = new X509ExtendedKeyManager() {
            private static final String ALIAS = "portal_adb";

            @Override
            public String[] getClientAliases(String keyType, Principal[] issuers) {
                return new String[]{ALIAS};
            }

            @Override
            public String chooseClientAlias(String[] keyType, Principal[] issuers, Socket socket) {
                return ALIAS;
            }

            @Override
            public String chooseEngineClientAlias(String[] keyType, Principal[] issuers, SSLEngine engine) {
                return ALIAS;
            }

            @Override
            public String[] getServerAliases(String keyType, Principal[] issuers) {
                return null;
            }

            @Override
            public String chooseServerAlias(String keyType, Principal[] issuers, Socket socket) {
                return null;
            }

            @Override
            public X509Certificate[] getCertificateChain(String alias) {
                return new X509Certificate[]{ks.certificate};
            }

            @Override
            public PrivateKey getPrivateKey(String alias) {
                return ks.privateKey;
            }
        };

        TrustManager tm = new X509TrustManager() {
            @Override
            public void checkClientTrusted(X509Certificate[] chain, String authType) {
            }

            @Override
            public void checkServerTrusted(X509Certificate[] chain, String authType) {
            }

            @Override
            public X509Certificate[] getAcceptedIssuers() {
                return new X509Certificate[0];
            }
        };

        SSLContext ctx = SSLContext.getInstance("TLSv1.3");
        ctx.init(new KeyManager[]{km}, new TrustManager[]{tm}, new SecureRandom());
        return ctx;
    }

    /**
     * Exact pure-Java implementation of BoringSSL's SPAKE2 over Ed25519 (spake25519.cc, Alice role).
     */
    static final class Spake25519 {
        // Ed25519 field prime p = 2^255 - 19
        private static final BigInteger P = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19));
        // Ed25519 subgroup order L = 2^252 + 27742317777372353535851937790883648493
        private static final BigInteger L = BigInteger.ONE.shiftLeft(252)
                .add(new BigInteger("27742317777372353535851937790883648493"));
        // Curve constant d = -121665 / 121666 mod p
        private static final BigInteger D = BigInteger.valueOf(-121665)
                .multiply(BigInteger.valueOf(121666).modInverse(P)).mod(P);
        // sqrt(-1) mod p = 2^((p-1)/4) mod p
        private static final BigInteger SQRT_M1 = BigInteger.valueOf(2)
                .modPow(P.subtract(BigInteger.ONE).shiftRight(2), P);
        private static final BigInteger P_PLUS_3_DIV_8 = P.add(BigInteger.valueOf(3)).shiftRight(3);

        // Standard Ed25519 base point B
        private static final Point BASE_B = decodeBasePoint();
        // BoringSSL SPAKE2 fixed generators M and N (spake25519.cc)
        private static final Point POINT_M = decodePoint(hexToBytes(
                "5ada7e4bf6ddd9adb6626d32131c6b5c51a1e347a3478f53cfcf441b88eed12e"));
        private static final Point POINT_N = decodePoint(hexToBytes(
                "10e3df0ae37d8e7a99b5fe74b44672103dbddcbd06af680d71329a11693bc778"));

        private final byte[] myName;
        private final byte[] theirName;
        private BigInteger privateKey;
        private byte[] passwordHash;
        private BigInteger passwordScalar;
        private byte[] myMsg;

        Spake25519(byte[] myName, byte[] theirName) {
            this.myName = myName;
            this.theirName = theirName;
        }

        byte[] generateMessage(byte[] password) throws Exception {
            byte[] rand = new byte[64];
            new SecureRandom().nextBytes(rand);
            // Match BoringSSL: x25519_sc_reduce(rand), then left_shift_3 (multiply by cofactor 8).
            BigInteger priv = fromLittleEndian(rand).mod(L).shiftLeft(3);
            this.privateKey = priv;

            MessageDigest sha512 = MessageDigest.getInstance("SHA-512");
            this.passwordHash = sha512.digest(password);
            this.passwordScalar = fromLittleEndian(this.passwordHash).mod(L);

            Point p = BASE_B.multiply(priv);
            Point mask = POINT_M.multiply(this.passwordScalar);
            Point msgPoint = p.add(mask);
            this.myMsg = msgPoint.encode();
            return this.myMsg;
        }

        byte[] processMessage(byte[] theirMsg) throws Exception {
            Point qStar = decodePoint(theirMsg);
            Point peersMask = POINT_N.multiply(this.passwordScalar);
            Point qExt = qStar.add(peersMask.negate());
            Point dhShared = qExt.multiply(this.privateKey);
            byte[] dhBytes = dhShared.encode();

            MessageDigest sha512 = MessageDigest.getInstance("SHA-512");
            updateLenPrefixed(sha512, myName);
            updateLenPrefixed(sha512, theirName);
            updateLenPrefixed(sha512, myMsg);
            updateLenPrefixed(sha512, theirMsg);
            updateLenPrefixed(sha512, dhBytes);
            updateLenPrefixed(sha512, passwordHash);
            return sha512.digest();
        }

        private static void updateLenPrefixed(MessageDigest md, byte[] data) {
            byte[] lenLe = new byte[8];
            ByteBuffer.wrap(lenLe).order(ByteOrder.LITTLE_ENDIAN).putLong(data.length);
            md.update(lenLe);
            md.update(data);
        }

        private static Point decodeBasePoint() {
            BigInteger by = BigInteger.valueOf(4).multiply(BigInteger.valueOf(5).modInverse(P)).mod(P);
            BigInteger bx = recoverX(by, false);
            return Point.fromAffine(bx, by);
        }

        private static BigInteger recoverX(BigInteger y, boolean xOdd) {
            BigInteger y2 = y.multiply(y).mod(P);
            BigInteger u = y2.subtract(BigInteger.ONE).mod(P);
            BigInteger v = D.multiply(y2).add(BigInteger.ONE).mod(P);
            BigInteger x2 = u.multiply(v.modInverse(P)).mod(P);
            BigInteger x = x2.modPow(P_PLUS_3_DIV_8, P);
            if (!x.multiply(x).mod(P).equals(x2)) {
                x = x.multiply(SQRT_M1).mod(P);
            }
            if (!x.multiply(x).mod(P).equals(x2)) {
                throw new IllegalArgumentException("Point not on Ed25519 curve");
            }
            if (x.testBit(0) != xOdd) {
                x = P.subtract(x).mod(P);
            }
            return x;
        }

        private static Point decodePoint(byte[] encoded) {
            if (encoded == null || encoded.length != 32) {
                throw new IllegalArgumentException("Invalid Ed25519 point length");
            }
            byte[] copy = Arrays.copyOf(encoded, 32);
            boolean xOdd = (copy[31] & 0x80) != 0;
            copy[31] &= 0x7F;
            BigInteger y = fromLittleEndian(copy);
            if (y.compareTo(P) >= 0) {
                throw new IllegalArgumentException("Ed25519 y out of range");
            }
            BigInteger x = recoverX(y, xOdd);
            return Point.fromAffine(x, y);
        }

        private static BigInteger fromLittleEndian(byte[] le) {
            byte[] be = new byte[le.length + 1];
            for (int i = 0; i < le.length; i++) {
                be[be.length - 1 - i] = le[i];
            }
            return new BigInteger(be);
        }

        private static byte[] hexToBytes(String hex) {
            byte[] out = new byte[hex.length() / 2];
            for (int i = 0; i < out.length; i++) {
                out[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
            }
            return out;
        }

        /**
         * Extended twisted Edwards coordinates (X:Y:Z:T) where x=X/Z, y=Y/Z, x*y=T/Z.
         */
        private static final class Point {
            static final Point IDENTITY = new Point(BigInteger.ZERO, BigInteger.ONE, BigInteger.ONE, BigInteger.ZERO);

            final BigInteger x;
            final BigInteger y;
            final BigInteger z;
            final BigInteger t;

            Point(BigInteger x, BigInteger y, BigInteger z, BigInteger t) {
                this.x = x;
                this.y = y;
                this.z = z;
                this.t = t;
            }

            static Point fromAffine(BigInteger ax, BigInteger ay) {
                return new Point(ax, ay, BigInteger.ONE, ax.multiply(ay).mod(P));
            }

            Point negate() {
                return new Point(P.subtract(x).mod(P), y, z, P.subtract(t).mod(P));
            }

            Point add(Point o) {
                BigInteger a = y.subtract(x).multiply(o.y.subtract(o.x)).mod(P);
                BigInteger b = y.add(x).multiply(o.y.add(o.x)).mod(P);
                BigInteger c = BigInteger.valueOf(2).multiply(t).multiply(o.t).multiply(D).mod(P);
                BigInteger d = BigInteger.valueOf(2).multiply(z).multiply(o.z).mod(P);
                BigInteger e = b.subtract(a).mod(P);
                BigInteger f = d.subtract(c).mod(P);
                BigInteger g = d.add(c).mod(P);
                BigInteger h = b.add(a).mod(P);
                return new Point(
                        e.multiply(f).mod(P),
                        g.multiply(h).mod(P),
                        f.multiply(g).mod(P),
                        e.multiply(h).mod(P)
                );
            }

            Point multiply(BigInteger scalar) {
                Point res = IDENTITY;
                Point addend = this;
                for (int i = 0; i < scalar.bitLength(); i++) {
                    if (scalar.testBit(i)) {
                        res = res.add(addend);
                    }
                    addend = addend.add(addend);
                }
                return res;
            }

            byte[] encode() {
                BigInteger zInv = z.modInverse(P);
                BigInteger ax = x.multiply(zInv).mod(P);
                BigInteger ay = y.multiply(zInv).mod(P);
                byte[] out = new byte[32];
                byte[] be = ay.toByteArray();
                for (int i = 0; i < be.length; i++) {
                    int idx = be.length - 1 - i;
                    if (i < 32) {
                        out[i] = be[idx];
                    }
                }
                if (ax.testBit(0)) {
                    out[31] |= (byte) 0x80;
                }
                return out;
            }
        }
    }
}
