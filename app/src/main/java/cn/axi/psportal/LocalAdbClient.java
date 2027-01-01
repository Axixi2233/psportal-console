package cn.axi.psportal;

import android.content.Context;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import javax.crypto.Cipher;
import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509ExtendedKeyManager;
import javax.net.ssl.X509TrustManager;

/**
 * Minimal pure-Java loopback ADB-over-TLS client connecting to 127.0.0.1:<tlsPort>.
 * Enables real process listing (ps) and real app termination (am force-stop) on Android 13
 * without root or third-party dependencies.
 */
final class LocalAdbClient {
    private static final String TAG = "PortalConsole";

    private static final int A_CNXN = 0x4e584e43;
    private static final int A_AUTH = 0x48545541;
    private static final int A_STLS = 0x534c5453;
    private static final int A_OPEN = 0x4e45504f;
    private static final int A_OKAY = 0x59414b4f;
    private static final int A_CLSE = 0x45534c43;
    private static final int A_WRTE = 0x45545257;

    private static final int ADB_AUTH_TOKEN = 1;
    private static final int ADB_AUTH_SIGNATURE = 2;
    private static final int ADB_AUTH_PUBLICKEY = 3;
    private static final int STLS_VERSION = 0x01000000;

    // Standard DER DigestInfo prefix for SHA-1 used by Android ADB RSA token authentication.
    private static final byte[] SHA1_DIGEST_INFO_PREFIX = {
            0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e,
            0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14
    };

    private static final int ADB_VERSION = 0x01000001;
    private static final int ADB_MAXDATA = 256 * 1024;
    private static final int CONNECT_TIMEOUT_MS = 2500;
    private static final int READ_TIMEOUT_MS = 4500;
    private static final int INSTALL_TIMEOUT_MS = 120_000;

    interface InstallProgressListener {
        void onInstallProgress(int percent);
    }

    static final class ShellResult {
        final boolean ok;
        final String output;
        final String error;

        ShellResult(boolean ok, String output, String error) {
            this.ok = ok;
            this.output = output;
            this.error = error;
        }
    }

    private static final class AdbPacket {
        final int cmd;
        final int arg0;
        final int arg1;
        final byte[] data;

        AdbPacket(int cmd, int arg0, int arg1, byte[] data) {
            this.cmd = cmd;
            this.arg0 = arg0;
            this.arg1 = arg1;
            this.data = data;
        }
    }

    private LocalAdbClient() {
    }

    static String ensureAndLogPublicKey(Context context) {
        try {
            LocalAdbKeyStore ks = LocalAdbKeyStore.loadOrCreate(context);
            Log.i(TAG, "PORTAL_ADB_PUBKEY=" + ks.adbPublicKey);
            return ks.adbPublicKey;
        } catch (Exception e) {
            Log.w(TAG, "Failed to initialize local ADB keystore", e);
            return null;
        }
    }

    /**
     * Initiates a one-time plain TCP ADB handshake to 127.0.0.1:5555 so AdbDebuggingManager
     * sees our app's public key and allows one-shot authorization via `service call adb`.
     */
    static void triggerTcp5555PublicKeyRegistration(Context context, int tcpPort) {
        if (tcpPort <= 0) {
            return;
        }
        try {
            LocalAdbKeyStore ks = LocalAdbKeyStore.loadOrCreate(context);
            try (Socket socket = new Socket()) {
                socket.connect(new InetSocketAddress("127.0.0.1", tcpPort), 2000);
                socket.setSoTimeout(4500);
                OutputStream out = socket.getOutputStream();
                DataInputStream in = new DataInputStream(socket.getInputStream());
                writePacket(out, A_CNXN, ADB_VERSION, ADB_MAXDATA, "host::\0".getBytes(StandardCharsets.UTF_8));
                AdbPacket reply = readPacket(in);
                if (reply.cmd == A_AUTH && reply.arg0 == ADB_AUTH_TOKEN) {
                    byte[] pubBytes = (ks.adbPublicKey + "\0").getBytes(StandardCharsets.UTF_8);
                    writePacket(out, A_AUTH, ADB_AUTH_PUBLICKEY, 0, pubBytes);
                    // Briefly keep socket open while system processes key registration
                    try {
                        readPacket(in);
                    } catch (IOException ignored) {
                    }
                }
            }
        } catch (Exception e) {
            Log.d(TAG, "TCP5555 pubkey probe ended: " + e.getMessage());
        }
    }

    static ShellResult runShellViaTls(Context context, int tlsPort, String shellCommand) {
        return runShellOnPort(context, tlsPort, shellCommand, READ_TIMEOUT_MS);
    }

    /**
     * Runs a shell command over loopback ADB, preferring Android 13 ADB-TLS when available
     * and falling back to loopback ADB-TCP (e.g. 127.0.0.1:5555) using our stored RSA key so
     * Wi-Fi management still works even when Wi-Fi is switching or temporarily disconnected.
     * If `adbd` was stopped by Android during a Wi-Fi transition, automatically re-enables
     * `adb_enabled=1` (and `adb_wifi_enabled=1` when on Wi-Fi) and retries once ready.
     */
    static ShellResult runShellBestEffort(Context context, int tlsPort, String shellCommand, int readTimeoutMs) {
        ShellResult tlsRes = null;
        if (tlsPort > 0) {
            tlsRes = runShellOnPort(context, tlsPort, shellCommand, readTimeoutMs);
            if (tlsRes.ok) {
                return tlsRes;
            }
        }
        int tcpPort = parseTcpPort(PortalSystemHelper.getSystemProperty("service.adb.tcp.port"));
        if (tcpPort > 0 && tcpPort != tlsPort) {
            ShellResult tcpRes = runShellOnPort(context, tcpPort, shellCommand, readTimeoutMs);
            if (tcpRes.ok) {
                return tcpRes;
            }
            // Self-heal: if adbd was stopped mid-Wi-Fi-switch, re-enable it and wait briefly for tcp:5555.
            if (PortalSystemHelper.hasWriteSecureSettings(context)) {
                PortalSystemHelper.ensureLocalAdbDaemonEnabled(context);
                if (waitForLoopbackPort(tcpPort, 1500)) {
                    ShellResult retryRes = runShellOnPort(context, tcpPort, shellCommand, readTimeoutMs);
                    if (retryRes.ok) {
                        return retryRes;
                    }
                    return retryRes;
                }
            }
            return tlsRes != null ? tlsRes : tcpRes;
        }
        return tlsRes != null ? tlsRes : new ShellResult(false, "", "本地无线 ADB 端口未就绪");
    }

    private static boolean waitForLoopbackPort(int port, int maxWaitMs) {
        long deadline = android.os.SystemClock.uptimeMillis() + maxWaitMs;
        while (android.os.SystemClock.uptimeMillis() < deadline) {
            try (Socket probe = new Socket()) {
                probe.connect(new InetSocketAddress("127.0.0.1", port), 200);
                return true;
            } catch (IOException ignored) {
                try {
                    Thread.sleep(120L);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
        }
        return false;
    }

    private static int parseTcpPort(String raw) {
        if (raw == null || raw.isEmpty()) {
            return -1;
        }
        try {
            int p = Integer.parseInt(raw.trim());
            return (p > 0 && p <= 65535) ? p : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static byte[] signAdbToken(PrivateKey privateKey, byte[] token) throws Exception {
        byte[] digestInfo = new byte[SHA1_DIGEST_INFO_PREFIX.length + token.length];
        System.arraycopy(SHA1_DIGEST_INFO_PREFIX, 0, digestInfo, 0, SHA1_DIGEST_INFO_PREFIX.length);
        System.arraycopy(token, 0, digestInfo, SHA1_DIGEST_INFO_PREFIX.length, token.length);
        Cipher cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding");
        cipher.init(Cipher.ENCRYPT_MODE, privateKey);
        return cipher.doFinal(digestInfo);
    }

    private static ShellResult runShellOnPort(Context context, int port, String shellCommand, int readTimeoutMs) {
        if (port <= 0) {
            return new ShellResult(false, "", "无线 ADB 端口未就绪");
        }
        int timeout = Math.max(READ_TIMEOUT_MS, readTimeoutMs);
        try {
            LocalAdbKeyStore ks = LocalAdbKeyStore.loadOrCreate(context);
            SSLContext sslContext = buildSslContext(ks);

            try (Socket raw = new Socket()) {
                raw.connect(new InetSocketAddress("127.0.0.1", port), CONNECT_TIMEOUT_MS);
                raw.setSoTimeout(timeout);

                OutputStream plainOut = raw.getOutputStream();
                DataInputStream plainIn = new DataInputStream(raw.getInputStream());

                // 1. Plain TCP CNXN -> handle STLS (wireless debugging), AUTH (TCP 5555), or direct CNXN
                writePacket(plainOut, A_CNXN, ADB_VERSION, ADB_MAXDATA, "host::\0".getBytes(StandardCharsets.UTF_8));
                AdbPacket firstReply = readPacket(plainIn);

                OutputStream out;
                DataInputStream in;
                SSLSocket ssl = null;
                if (firstReply.cmd == A_STLS) {
                    writePacket(plainOut, A_STLS, STLS_VERSION, 0, null);
                    ssl = (SSLSocket) sslContext.getSocketFactory()
                            .createSocket(raw, "127.0.0.1", port, true);
                    ssl.setSoTimeout(timeout);
                    ssl.startHandshake();
                    out = ssl.getOutputStream();
                    in = new DataInputStream(ssl.getInputStream());
                    AdbPacket tlsCnxn = readPacket(in);
                    if (tlsCnxn.cmd != A_CNXN) {
                        return new ShellResult(false, "", "TLS 握手后未收到 CNXN (cmd=0x" + Integer.toHexString(tlsCnxn.cmd) + ")");
                    }
                } else if (firstReply.cmd == A_AUTH && firstReply.arg0 == ADB_AUTH_TOKEN) {
                    byte[] sig = signAdbToken(ks.privateKey, firstReply.data);
                    writePacket(plainOut, A_AUTH, ADB_AUTH_SIGNATURE, 0, sig);
                    AdbPacket authReply = readPacket(plainIn);
                    if (authReply.cmd != A_CNXN) {
                        return new ShellResult(false, "", "本地 TCP ADB 密钥未授权 (cmd=0x" + Integer.toHexString(authReply.cmd) + ")");
                    }
                    out = plainOut;
                    in = plainIn;
                } else if (firstReply.cmd == A_CNXN) {
                    out = plainOut;
                    in = plainIn;
                } else {
                    return new ShellResult(false, "", "本地无线 ADB 未授权或握手失败 (cmd=0x" + Integer.toHexString(firstReply.cmd) + ")");
                }

                int localId = 1;
                byte[] openPayload = ("shell:" + shellCommand + "\0").getBytes(StandardCharsets.UTF_8);
                writePacket(out, A_OPEN, localId, 0, openPayload);

                int remoteId = 0;
                ByteArrayOutputStream captured = new ByteArrayOutputStream();
                while (true) {
                    AdbPacket pkt;
                    try {
                        pkt = readPacket(in);
                    } catch (EOFException eof) {
                        break;
                    }
                    if (pkt.cmd == A_OKAY && pkt.arg1 == localId) {
                        remoteId = pkt.arg0;
                    } else if (pkt.cmd == A_WRTE && pkt.arg1 == localId) {
                        if (remoteId == 0) {
                            remoteId = pkt.arg0;
                        }
                        if (pkt.data.length > 0) {
                            captured.write(pkt.data, 0, pkt.data.length);
                        }
                        writePacket(out, A_OKAY, localId, remoteId, null);
                    } else if (pkt.cmd == A_CLSE && pkt.arg1 == localId) {
                        if (remoteId != 0) {
                            try {
                                writePacket(out, A_CLSE, localId, remoteId, null);
                            } catch (IOException ignored) {
                            }
                        }
                        break;
                    }
                }
                if (ssl != null) {
                    try {
                        ssl.close();
                    } catch (IOException ignored) {
                    }
                }
                return new ShellResult(true, captured.toString("UTF-8"), null);
            }
        } catch (Exception e) {
            Log.w(TAG, "Local ADB command failed (port=" + port + ")", e);
            return new ShellResult(false, "", e.getMessage());
        }
    }

    static Set<String> queryRunningPackages(Context context, int tlsPort) {
        ShellResult res = runShellBestEffort(context, tlsPort, "ps -A -o NAME", READ_TIMEOUT_MS);
        if (!res.ok) {
            return null;
        }
        Set<String> running = new HashSet<>();
        String[] lines = res.output.split("\\r?\\n");
        for (String raw : lines) {
            String name = raw.trim();
            if (name.isEmpty() || "NAME".equals(name)) {
                continue;
            }
            int colon = name.indexOf(':');
            if (colon > 0) {
                name = name.substring(0, colon);
            }
            running.add(name);
        }
        return running;
    }

    static ShellResult forceStopPackage(Context context, int tlsPort, String packageName) {
        if (!isSafePackageName(packageName)) {
            return new ShellResult(false, "", "非法包名");
        }
        return runShellBestEffort(context, tlsPort, "am force-stop " + packageName, READ_TIMEOUT_MS);
    }

    static ShellResult uninstallPackage(Context context, int tlsPort, String packageName) {
        if (!isSafePackageName(packageName)) {
            return new ShellResult(false, "", "非法包名");
        }
        if (packageName.equals(context.getPackageName())) {
            return new ShellResult(false, "", "不能卸载控制台自身");
        }
        return runShellBestEffort(context, tlsPort, "pm uninstall " + packageName, READ_TIMEOUT_MS);
    }

    /**
     * Streams a local APK file directly into Android PackageManager over loopback ADB-TLS
     * using `exec:cmd package install -r -S <size>` (8-bit clean binary pipe, no PTY mangling,
     * zero temp files on /sdcard or /data/local/tmp).
     */
    static ShellResult installApkFile(
            Context context,
            int tlsPort,
            File apkFile,
            InstallProgressListener progressListener) {
        if (tlsPort <= 0) {
            return new ShellResult(false, "", "无线 ADB 端口未就绪");
        }
        if (apkFile == null || !apkFile.exists() || apkFile.length() <= 0) {
            return new ShellResult(false, "", "安装包文件无效");
        }
        final long totalBytes = apkFile.length();
        try {
            LocalAdbKeyStore ks = LocalAdbKeyStore.loadOrCreate(context);
            SSLContext sslContext = buildSslContext(ks);

            try (Socket raw = new Socket()) {
                raw.connect(new InetSocketAddress("127.0.0.1", tlsPort), CONNECT_TIMEOUT_MS);
                raw.setSoTimeout(INSTALL_TIMEOUT_MS);

                OutputStream plainOut = raw.getOutputStream();
                DataInputStream plainIn = new DataInputStream(raw.getInputStream());

                writePacket(plainOut, A_CNXN, ADB_VERSION, ADB_MAXDATA, "host::\0".getBytes(StandardCharsets.UTF_8));
                AdbPacket firstReply = readPacket(plainIn);

                OutputStream out;
                DataInputStream in;
                SSLSocket ssl = null;
                int peerMaxData;
                if (firstReply.cmd == A_STLS) {
                    writePacket(plainOut, A_STLS, STLS_VERSION, 0, null);
                    ssl = (SSLSocket) sslContext.getSocketFactory()
                            .createSocket(raw, "127.0.0.1", tlsPort, true);
                    ssl.setSoTimeout(INSTALL_TIMEOUT_MS);
                    ssl.startHandshake();
                    out = ssl.getOutputStream();
                    in = new DataInputStream(ssl.getInputStream());
                    AdbPacket tlsCnxn = readPacket(in);
                    if (tlsCnxn.cmd != A_CNXN) {
                        return new ShellResult(false, "", "TLS 握手失败 (cmd=0x" + Integer.toHexString(tlsCnxn.cmd) + ")");
                    }
                    peerMaxData = tlsCnxn.arg1;
                } else if (firstReply.cmd == A_CNXN) {
                    out = plainOut;
                    in = plainIn;
                    peerMaxData = firstReply.arg1;
                } else {
                    return new ShellResult(false, "", "本地无线 ADB 未授权或握手失败");
                }

                int chunkCap = Math.min(64 * 1024, Math.max(4096, peerMaxData > 0 ? peerMaxData : 64 * 1024));
                int localId = 1;
                String execCmd = "exec:cmd package install -r -S " + totalBytes + "\0";
                writePacket(out, A_OPEN, localId, 0, execCmd.getBytes(StandardCharsets.UTF_8));

                int remoteId = 0;
                ByteArrayOutputStream captured = new ByteArrayOutputStream();
                while (remoteId == 0) {
                    AdbPacket pkt = readPacket(in);
                    if (pkt.cmd == A_OKAY && pkt.arg1 == localId) {
                        remoteId = pkt.arg0;
                    } else if (pkt.cmd == A_CLSE && pkt.arg1 == localId) {
                        return new ShellResult(false, "", "安装通道被系统关闭");
                    }
                }

                boolean remoteClosed = false;
                byte[] buf = new byte[chunkCap];
                long sent = 0;
                int lastPct = -1;
                try (InputStream fis = new FileInputStream(apkFile)) {
                    int n;
                    while (!remoteClosed && (n = fis.read(buf)) > 0) {
                        byte[] chunk;
                        if (n == buf.length) {
                            chunk = buf;
                        } else {
                            chunk = new byte[n];
                            System.arraycopy(buf, 0, chunk, 0, n);
                        }
                        writePacket(out, A_WRTE, localId, remoteId, chunk);
                        sent += n;

                        // Wait for flow-control OKAY while draining any stdout WRTE packets
                        while (true) {
                            AdbPacket pkt = readPacket(in);
                            if (pkt.cmd == A_OKAY && pkt.arg1 == localId) {
                                break;
                            } else if (pkt.cmd == A_WRTE && pkt.arg1 == localId) {
                                if (pkt.data.length > 0) {
                                    captured.write(pkt.data, 0, pkt.data.length);
                                }
                                writePacket(out, A_OKAY, localId, remoteId, null);
                            } else if (pkt.cmd == A_CLSE && pkt.arg1 == localId) {
                                remoteClosed = true;
                                break;
                            }
                        }

                        if (progressListener != null) {
                            int pct = (int) Math.min(99L, (sent * 100L) / totalBytes);
                            if (pct != lastPct) {
                                lastPct = pct;
                                progressListener.onInstallProgress(pct);
                            }
                        }
                    }
                }

                // Drain remaining installer output until CLSE
                while (!remoteClosed) {
                    AdbPacket pkt;
                    try {
                        pkt = readPacket(in);
                    } catch (EOFException eof) {
                        break;
                    }
                    if (pkt.cmd == A_WRTE && pkt.arg1 == localId) {
                        if (pkt.data.length > 0) {
                            captured.write(pkt.data, 0, pkt.data.length);
                        }
                        writePacket(out, A_OKAY, localId, remoteId, null);
                    } else if (pkt.cmd == A_CLSE && pkt.arg1 == localId) {
                        try {
                            writePacket(out, A_CLSE, localId, remoteId, null);
                        } catch (IOException ignored) {
                        }
                        break;
                    }
                }

                if (ssl != null) {
                    try {
                        ssl.close();
                    } catch (IOException ignored) {
                    }
                }
                if (progressListener != null) {
                    progressListener.onInstallProgress(100);
                }
                String output = captured.toString("UTF-8").trim();
                boolean success = output.contains("Success");
                return new ShellResult(success, output, success ? null : (output.isEmpty() ? "安装无响应" : output));
            }
        } catch (Exception e) {
            Log.w(TAG, "Local ADB-TLS APK install failed (port=" + tlsPort + ")", e);
            return new ShellResult(false, "", e.getMessage());
        }
    }

    static ShellResult forceStopPackages(Context context, int tlsPort, List<String> packageNames) {
        StringBuilder sb = new StringBuilder();
        for (String pkg : packageNames) {
            if (!isSafePackageName(pkg)) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append("; ");
            }
            sb.append("am force-stop ").append(pkg);
        }
        if (sb.length() == 0) {
            return new ShellResult(true, "", null);
        }
        return runShellViaTls(context, tlsPort, sb.toString());
    }

    private static boolean isSafePackageName(String pkg) {
        if (pkg == null || pkg.isEmpty()) {
            return false;
        }
        for (int i = 0; i < pkg.length(); i++) {
            char c = pkg.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z')
                    || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9')
                    || c == '.' || c == '_';
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    private static SSLContext buildSslContext(final LocalAdbKeyStore ks) throws Exception {
        KeyManager km = new X509ExtendedKeyManager() {
            @Override
            public String[] getClientAliases(String keyType, Principal[] issuers) {
                return new String[]{"portal"};
            }

            @Override
            public String chooseClientAlias(String[] keyType, Principal[] issuers, Socket socket) {
                return "portal";
            }

            @Override
            public String chooseEngineClientAlias(String[] keyType, Principal[] issuers, SSLEngine engine) {
                return "portal";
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

        SSLContext ctx;
        try {
            ctx = SSLContext.getInstance("TLSv1.3");
        } catch (Exception e) {
            ctx = SSLContext.getInstance("TLS");
        }
        ctx.init(new KeyManager[]{km}, new TrustManager[]{tm}, new SecureRandom());
        return ctx;
    }

    private static void writePacket(OutputStream out, int cmd, int arg0, int arg1, byte[] data) throws IOException {
        byte[] payload = data != null ? data : new byte[0];
        int crc = 0;
        for (byte b : payload) {
            crc += (b & 0xFF);
        }
        ByteBuffer hdr = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN);
        hdr.putInt(cmd);
        hdr.putInt(arg0);
        hdr.putInt(arg1);
        hdr.putInt(payload.length);
        hdr.putInt(crc);
        hdr.putInt(cmd ^ 0xffffffff);
        out.write(hdr.array());
        if (payload.length > 0) {
            out.write(payload);
        }
        out.flush();
    }

    static final class RawStreamSession {
        private final Socket raw;
        private final SSLSocket ssl;
        private final OutputStream out;
        private final DataInputStream in;
        private final int localId;
        private final int remoteId;
        private volatile boolean closed;

        RawStreamSession(Socket raw, SSLSocket ssl, OutputStream out, DataInputStream in, int localId, int remoteId) {
            this.raw = raw;
            this.ssl = ssl;
            this.out = out;
            this.in = in;
            this.localId = localId;
            this.remoteId = remoteId;
        }

        synchronized void writeRaw(byte[] data) throws IOException {
            if (closed) {
                throw new IOException("ADB stream closed");
            }
            writePacket(out, A_WRTE, localId, remoteId, data);
            // Drain the matching A_OKAY flow-control ack from adbd
            while (true) {
                AdbPacket pkt = readPacket(in);
                if (pkt.cmd == A_OKAY && pkt.arg1 == localId) {
                    return;
                } else if (pkt.cmd == A_WRTE && pkt.arg1 == localId) {
                    writePacket(out, A_OKAY, localId, remoteId, null);
                } else if (pkt.cmd == A_CLSE && pkt.arg1 == localId) {
                    closed = true;
                    throw new IOException("Remote ADB stream closed");
                }
            }
        }

        boolean isClosed() {
            return closed;
        }

        void close() {
            if (closed) {
                return;
            }
            closed = true;
            try {
                writePacket(out, A_CLSE, localId, remoteId, null);
            } catch (Exception ignored) {
            }
            if (ssl != null) {
                try {
                    ssl.close();
                } catch (Exception ignored) {
                }
            }
            try {
                raw.close();
            } catch (Exception ignored) {
            }
        }
    }

    /**
     * Requests `adbd` on loopback to restart as root (`root:` service, works on ro.debuggable=1).
     */
    static boolean requestRoot(Context context, int port) {
        if (port <= 0) {
            return false;
        }
        try {
            RawStreamSession s = openRawStream(context, port, "root:");
            if (s != null) {
                s.close();
                return true;
            }
        } catch (Exception e) {
            Log.d(TAG, "requestRoot on port " + port + ": " + e.getMessage());
        }
        return false;
    }

    /**
     * Opens a persistent raw binary ADB stream (e.g. `exec:cat > /dev/hidg0`) over loopback ADB.
     */
    static RawStreamSession openRawStream(Context context, int port, String service) throws Exception {
        if (port <= 0) {
            throw new IOException("无线 ADB 端口未就绪");
        }
        LocalAdbKeyStore ks = LocalAdbKeyStore.loadOrCreate(context);
        SSLContext sslContext = buildSslContext(ks);
        Socket raw = new Socket();
        SSLSocket ssl = null;
        try {
            raw.connect(new InetSocketAddress("127.0.0.1", port), CONNECT_TIMEOUT_MS);
            raw.setTcpNoDelay(true);
            raw.setSoTimeout(READ_TIMEOUT_MS);

            OutputStream plainOut = raw.getOutputStream();
            DataInputStream plainIn = new DataInputStream(raw.getInputStream());

            writePacket(plainOut, A_CNXN, ADB_VERSION, ADB_MAXDATA, "host::\0".getBytes(StandardCharsets.UTF_8));
            AdbPacket firstReply = readPacket(plainIn);

            OutputStream out;
            DataInputStream in;
            if (firstReply.cmd == A_STLS) {
                writePacket(plainOut, A_STLS, STLS_VERSION, 0, null);
                ssl = (SSLSocket) sslContext.getSocketFactory()
                        .createSocket(raw, "127.0.0.1", port, true);
                ssl.setTcpNoDelay(true);
                ssl.setSoTimeout(READ_TIMEOUT_MS);
                ssl.startHandshake();
                out = ssl.getOutputStream();
                in = new DataInputStream(ssl.getInputStream());
                AdbPacket tlsCnxn = readPacket(in);
                if (tlsCnxn.cmd != A_CNXN) {
                    throw new IOException("TLS 握手未收到 CNXN");
                }
            } else if (firstReply.cmd == A_AUTH && firstReply.arg0 == ADB_AUTH_TOKEN) {
                byte[] sig = signAdbToken(ks.privateKey, firstReply.data);
                writePacket(plainOut, A_AUTH, ADB_AUTH_SIGNATURE, 0, sig);
                AdbPacket authReply = readPacket(plainIn);
                if (authReply.cmd != A_CNXN) {
                    throw new IOException("本地 TCP ADB 密钥未授权");
                }
                out = plainOut;
                in = plainIn;
            } else if (firstReply.cmd == A_CNXN) {
                out = plainOut;
                in = plainIn;
            } else {
                throw new IOException("本地无线 ADB 握手失败");
            }

            int localId = 1;
            writePacket(out, A_OPEN, localId, 0, (service + "\0").getBytes(StandardCharsets.UTF_8));
            while (true) {
                AdbPacket pkt = readPacket(in);
                if (pkt.cmd == A_OKAY && pkt.arg1 == localId) {
                    return new RawStreamSession(raw, ssl, out, in, localId, pkt.arg0);
                } else if (pkt.cmd == A_CLSE && pkt.arg1 == localId) {
                    throw new IOException("ADB 服务拒绝打开: " + service);
                }
            }
        } catch (Exception e) {
            if (ssl != null) {
                try {
                    ssl.close();
                } catch (Exception ignored) {
                }
            }
            try {
                raw.close();
            } catch (Exception ignored) {
            }
            throw e;
        }
    }

    private static AdbPacket readPacket(DataInputStream in) throws IOException {
        byte[] hdrBytes = new byte[24];
        in.readFully(hdrBytes);
        ByteBuffer hdr = ByteBuffer.wrap(hdrBytes).order(ByteOrder.LITTLE_ENDIAN);
        int cmd = hdr.getInt();
        int arg0 = hdr.getInt();
        int arg1 = hdr.getInt();
        int len = hdr.getInt();
        hdr.getInt(); // crc
        hdr.getInt(); // magic
        if (len < 0 || len > ADB_MAXDATA * 2) {
            throw new IOException("Invalid ADB packet length: " + len);
        }
        byte[] payload = new byte[len];
        if (len > 0) {
            in.readFully(payload);
        }
        return new AdbPacket(cmd, arg0, arg1, payload);
    }
}
