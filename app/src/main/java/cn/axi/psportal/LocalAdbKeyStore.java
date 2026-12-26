package cn.axi.psportal;

import android.content.Context;
import android.util.Base64;
import android.util.Log;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;

/**
 * Generates and persists a dedicated RSA-2048 keypair, self-signed X.509 v3 certificate,
 * and Android ADB mincrypt public key string in device-protected storage.
 */
final class LocalAdbKeyStore {
    private static final String TAG = "PortalConsole";
    private static final String FILE_PRIV = "portal_adb_priv.pk8";
    private static final String FILE_CERT = "portal_adb_cert.der";
    private static final String FILE_PUB = "portal_adb_pub.txt";

    final PrivateKey privateKey;
    final X509Certificate certificate;
    final String adbPublicKey;

    private LocalAdbKeyStore(PrivateKey privateKey, X509Certificate certificate, String adbPublicKey) {
        this.privateKey = privateKey;
        this.certificate = certificate;
        this.adbPublicKey = adbPublicKey;
    }

    static synchronized LocalAdbKeyStore loadOrCreate(Context context) throws Exception {
        File dir = context.createDeviceProtectedStorageContext().getFilesDir();
        File privFile = new File(dir, FILE_PRIV);
        File certFile = new File(dir, FILE_CERT);
        File pubFile = new File(dir, FILE_PUB);

        if (privFile.exists() && certFile.exists() && pubFile.exists()) {
            try {
                byte[] privBytes = readAll(privFile);
                byte[] certBytes = readAll(certFile);
                String pubStr = new String(readAll(pubFile), StandardCharsets.UTF_8).trim();
                PrivateKey priv = KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(privBytes));
                X509Certificate cert = (X509Certificate) CertificateFactory.getInstance("X.509")
                        .generateCertificate(new ByteArrayInputStream(certBytes));
                if (!pubStr.isEmpty()) {
                    return new LocalAdbKeyStore(priv, cert, pubStr);
                }
            } catch (Exception e) {
                Log.w(TAG, "Existing local ADB keystore corrupted; regenerating", e);
            }
        }

        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(2048);
        KeyPair kp = kpg.generateKeyPair();
        RSAPublicKey rsaPub = (RSAPublicKey) kp.getPublic();

        byte[] certDer = buildSelfSignedX509(kp);
        X509Certificate cert = (X509Certificate) CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(certDer));
        String adbPub = encodeAdbPublicKey(rsaPub, "portal@local");

        writeAll(privFile, kp.getPrivate().getEncoded());
        writeAll(certFile, certDer);
        writeAll(pubFile, adbPub.getBytes(StandardCharsets.UTF_8));
        Log.i(TAG, "Generated dedicated local ADB RSA-2048 keypair");
        return new LocalAdbKeyStore(kp.getPrivate(), cert, adbPub);
    }

    /**
     * Encodes an RSA-2048 public key into Android ADB's 524-byte RSAPublicKey struct + Base64.
     */
    private static String encodeAdbPublicKey(RSAPublicKey pubKey, String userLabel) {
        final int numWords = 64; // 2048 / 32
        BigInteger n = pubKey.getModulus();
        BigInteger r32 = BigInteger.ONE.shiftLeft(32);
        BigInteger r = BigInteger.ONE.shiftLeft(2048);
        BigInteger rr = r.multiply(r).mod(n);
        BigInteger n0inv = n.mod(r32).modInverse(r32).negate().and(r32.subtract(BigInteger.ONE));

        ByteBuffer buf = ByteBuffer.allocate(524).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(numWords);
        buf.putInt(n0inv.intValue());

        BigInteger remN = n;
        for (int i = 0; i < numWords; i++) {
            buf.putInt(remN.and(r32.subtract(BigInteger.ONE)).intValue());
            remN = remN.shiftRight(32);
        }

        BigInteger remRR = rr;
        for (int i = 0; i < numWords; i++) {
            buf.putInt(remRR.and(r32.subtract(BigInteger.ONE)).intValue());
            remRR = remRR.shiftRight(32);
        }

        buf.putInt(pubKey.getPublicExponent().intValue());
        String b64 = Base64.encodeToString(buf.array(), Base64.NO_WRAP);
        return b64 + " " + userLabel;
    }

    /**
     * Pure-Java DER encoder for a valid self-signed X.509 v3 certificate (SHA256withRSA).
     */
    private static byte[] buildSelfSignedX509(KeyPair kp) throws Exception {
        // OID 1.2.840.113549.1.1.11 (sha256WithRSAEncryption) + NULL
        byte[] sha256WithRsaAlg = derSeq(concat(
                new byte[]{0x06, 0x09, 0x2a, (byte) 0x86, 0x48, (byte) 0x86, (byte) 0xf7, 0x0d, 0x01, 0x01, 0x0b},
                new byte[]{0x05, 0x00}
        ));

        // Version [0] EXPLICIT INTEGER 2 (v3)
        byte[] version = derTag(0xA0, derInt(BigInteger.valueOf(2)));

        // Positive 64-bit random serial number
        byte[] serialBytes = new byte[8];
        new SecureRandom().nextBytes(serialBytes);
        serialBytes[0] &= 0x7F;
        if (serialBytes[0] == 0) {
            serialBytes[0] = 1;
        }
        byte[] serial = derInt(new BigInteger(1, serialBytes));

        // DN: CN=PortalConsole
        byte[] cnAttr = derSeq(concat(
                new byte[]{0x06, 0x03, 0x55, 0x04, 0x03}, // OID 2.5.4.3 (CN)
                derTag(0x0C, "PortalConsole".getBytes(StandardCharsets.UTF_8))
        ));
        byte[] dn = derSeq(derTag(0x31, cnAttr));

        // Validity: 2020-01-01 to 2049-12-31 (UTCTime)
        byte[] validity = derSeq(concat(
                derTag(0x17, "200101000000Z".getBytes(StandardCharsets.US_ASCII)),
                derTag(0x17, "491231235959Z".getBytes(StandardCharsets.US_ASCII))
        ));

        // SubjectPublicKeyInfo is already DER-encoded by Java RSAPublicKey.getEncoded()
        byte[] spki = kp.getPublic().getEncoded();

        byte[] tbs = derSeq(concat(
                version,
                serial,
                sha256WithRsaAlg,
                dn,
                validity,
                dn,
                spki
        ));

        Signature sig = Signature.getInstance("SHA256withRSA");
        sig.initSign(kp.getPrivate());
        sig.update(tbs);
        byte[] sigBytes = sig.sign();

        byte[] sigBitString = derBitString(sigBytes);
        return derSeq(concat(tbs, sha256WithRsaAlg, sigBitString));
    }

    private static byte[] derInt(BigInteger value) {
        return derTag(0x02, value.toByteArray());
    }

    private static byte[] derSeq(byte[] content) {
        return derTag(0x30, content);
    }

    private static byte[] derBitString(byte[] bits) {
        byte[] body = new byte[bits.length + 1];
        body[0] = 0; // 0 unused bits
        System.arraycopy(bits, 0, body, 1, bits.length);
        return derTag(0x03, body);
    }

    private static byte[] derTag(int tag, byte[] content) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(tag);
        int len = content.length;
        if (len < 128) {
            out.write(len);
        } else if (len < 256) {
            out.write(0x81);
            out.write(len);
        } else if (len < 65536) {
            out.write(0x82);
            out.write((len >> 8) & 0xFF);
            out.write(len & 0xFF);
        } else {
            out.write(0x83);
            out.write((len >> 16) & 0xFF);
            out.write((len >> 8) & 0xFF);
            out.write(len & 0xFF);
        }
        out.write(content, 0, len);
        return out.toByteArray();
    }

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] p : parts) {
            out.write(p, 0, p.length);
        }
        return out.toByteArray();
    }

    private static byte[] readAll(File file) throws Exception {
        try (FileInputStream fis = new FileInputStream(file)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = fis.read(buf)) >= 0) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
    }

    private static void writeAll(File file, byte[] data) throws Exception {
        try (FileOutputStream fos = new FileOutputStream(file)) {
            fos.write(data);
        }
    }
}
