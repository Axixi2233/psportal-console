package cn.axi.psportal;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Bridges touch gestures from Portal Console's USB Touchpad overlay directly into Linux
 * USB Gadget HID (/dev/hidg0) via a single persistent loopback ADB root stream (`exec:cat > /dev/hidg0`).
 * Zero native libraries, works under SELinux Enforcing on Q-HEN Android 15.
 */
final class UsbHidTouchpadBridge {
    private static final String TAG = "PortalConsole";

    static final byte REPORT_ID_MOUSE = 0x01;
    static final byte REPORT_ID_KEYBOARD = 0x02;

    static final int MOD_LEFT_CTRL = 0x01;
    static final int MOD_LEFT_SHIFT = 0x02;
    static final int MOD_LEFT_ALT = 0x04;
    static final int MOD_LEFT_GUI = 0x08;

    static final int KEY_M = 0x10;
    static final int KEY_ESC = 0x29;
    static final int KEY_BACKSPACE = 0x2A;
    static final int KEY_TAB = 0x2B;
    static final int KEY_F13 = 0x68;

    // Fast (<10ms) check to kill only `cat` processes holding /dev/hidg0 open before unbinding UDC.
    // Linux 5.15.74 f_hid has a UAF panic if hid.usb0 is unbound while /dev/hidg0 is still open.
    private static final String CLOSE_HIDG0_HOLDERS =
            "if [ -e /dev/hidg0 ]; then "
            + "for pid in $(pidof cat 2>/dev/null); do "
            + "ls -l /proc/$pid/fd 2>/dev/null | grep -q '/dev/hidg0' && kill -9 $pid 2>/dev/null; "
            + "done; sleep 0.35; fi; ";

    // Composite 9-byte USB HID setup script on /config/usb_gadget/g1 (18d1:4ee8):
    //   Report ID 1 (Mouse, 9B: [0x01, buttons, dx, dy, wheel, 0, 0, 0, 0])
    //   Report ID 2 (Keyboard, 9B: [0x02, mods, 0x00, k1..k6])
    private static final String SETUP_HID_CMD =
            "G=/config/usb_gadget/g1; F=$G/functions/hid.usb0; "
            + "LEN=$(cat $F/report_length 2>/dev/null); "
            + "VID=$(cat $G/idVendor 2>/dev/null); PID=$(cat $G/idProduct 2>/dev/null); "
            + "if [ ! -e /dev/hidg0 ] || [ \"$LEN\" != \"9\" ] || [ \"$VID\" != \"0x18d1\" ] || [ \"$PID\" != \"0x4ee8\" ]; then "
            + CLOSE_HIDG0_HOLDERS
            + "UDC=$(cat $G/UDC 2>/dev/null); [ -z \"$UDC\" ] && UDC=$(ls /sys/class/udc 2>/dev/null | head -n 1); "
            + "echo '' > $G/UDC; "
            + "rm -f $G/configs/b.1/function1; mkdir -p $F; "
            + "echo 0 > $F/protocol; echo 0 > $F/subclass; echo 9 > $F/report_length; "
            + "printf '"
            + "\\x05\\x01\\x09\\x02\\xa1\\x01\\x85\\x01\\x09\\x01\\xa1\\x00"
            + "\\x05\\x09\\x19\\x01\\x29\\x03\\x15\\x00\\x25\\x01\\x95\\x03\\x75\\x01\\x81\\x02"
            + "\\x95\\x01\\x75\\x05\\x81\\x03"
            + "\\x05\\x01\\x09\\x30\\x09\\x31\\x09\\x38\\x15\\x81\\x25\\x7f\\x75\\x08\\x95\\x03\\x81\\x06"
            + "\\x95\\x04\\x75\\x08\\x81\\x03\\xc0\\xc0"
            + "\\x05\\x01\\x09\\x06\\xa1\\x01\\x85\\x02"
            + "\\x05\\x07\\x19\\xe0\\x29\\xe7\\x15\\x00\\x25\\x01\\x75\\x01\\x95\\x08\\x81\\x02"
            + "\\x95\\x01\\x75\\x08\\x81\\x01"
            + "\\x95\\x06\\x75\\x08\\x15\\x00\\x25\\x73\\x05\\x07\\x19\\x00\\x29\\x73\\x81\\x00\\xc0"
            + "' > $F/report_desc; "
            + "ln -s $F $G/configs/b.1/function1; "
            + "echo 0x18d1 > $G/idVendor; echo 0x4ee8 > $G/idProduct; "
            + "echo '' > $G/UDC 2>/dev/null; sleep 0.15; echo \"$UDC\" > $G/UDC 2>/dev/null; sleep 0.3; "
            + "if [ ! -e /dev/hidg0 ]; then echo '' > $G/UDC 2>/dev/null; sleep 0.15; echo \"$UDC\" > $G/UDC 2>/dev/null; sleep 0.3; fi; "
            + "fi; "
            + "[ -e /dev/hidg0 ] && echo HID_OK || echo HID_FAIL";

    interface PortProvider {
        int getPort();
        void requestRediscover();
    }

    interface StatusListener {
        void onStatus(boolean ready, boolean error, String text);
    }

    private final Context appContext;
    private final PortProvider portProvider;
    private final StatusListener statusListener;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();

    private final Object reportLock = new Object();
    private int pendingDx;
    private int pendingDy;
    private int pendingWheel;
    private int currentButtons;
    private boolean flushScheduled;

    private volatile LocalAdbClient.RawStreamSession session;
    private volatile boolean active;

    UsbHidTouchpadBridge(Context context, PortProvider portProvider, StatusListener statusListener) {
        this.appContext = context.getApplicationContext();
        this.portProvider = portProvider;
        this.statusListener = statusListener;
    }

    void start() {
        active = true;
        synchronized (reportLock) {
            pendingDx = 0;
            pendingDy = 0;
            pendingWheel = 0;
            currentButtons = 0;
            flushScheduled = false;
        }
        postStatus(false, false, "正在初始化 USB HID 触控板...");
        ioExecutor.execute(new Runnable() {
            @Override
            public void run() {
                connectInternal();
            }
        });
    }

    void stop() {
        active = false;
        synchronized (reportLock) {
            pendingDx = 0;
            pendingDy = 0;
            pendingWheel = 0;
            currentButtons = 0;
        }
        final LocalAdbClient.RawStreamSession s = session;
        session = null;
        if (s != null) {
            ioExecutor.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        // Release any held mouse buttons and keyboard keys before closing
                        s.writeRaw(mouseReport(0, 0, 0, 0));
                        s.writeRaw(keyReport(0, 0));
                    } catch (Exception ignored) {
                    }
                    s.close();
                    try {
                        Thread.sleep(250L);
                    } catch (InterruptedException ignored) {
                    }
                }
            });
        }
    }

    void destroy() {
        stop();
        ioExecutor.shutdownNow();
    }

    boolean isReady() {
        return active && session != null && !session.isClosed();
    }

    void sendMove(int dx, int dy) {
        if (!isReady() || (dx == 0 && dy == 0)) {
            return;
        }
        synchronized (reportLock) {
            pendingDx += dx;
            pendingDy += dy;
            scheduleFlushLocked();
        }
    }

    void sendWheel(int wheelDelta) {
        if (!isReady() || wheelDelta == 0) {
            return;
        }
        synchronized (reportLock) {
            pendingWheel += wheelDelta;
            scheduleFlushLocked();
        }
    }

    void setButtons(int buttonMask) {
        if (!isReady()) {
            return;
        }
        synchronized (reportLock) {
            currentButtons = buttonMask & 0x07;
            scheduleFlushLocked();
        }
    }

    void sendClick(final int buttonBit) {
        if (!isReady()) {
            return;
        }
        ioExecutor.execute(new Runnable() {
            @Override
            public void run() {
                LocalAdbClient.RawStreamSession s = session;
                if (!active || s == null || s.isClosed()) {
                    return;
                }
                try {
                    s.writeRaw(mouseReport(buttonBit & 0x07, 0, 0, 0));
                    Thread.sleep(24L);
                    s.writeRaw(mouseReport(currentButtons & 0x07, 0, 0, 0));
                } catch (Exception e) {
                    handleWriteError(e);
                }
            }
        });
    }

    void sendKeyTap(final int modifiers, final int hidUsage) {
        if (!isReady()) {
            return;
        }
        ioExecutor.execute(new Runnable() {
            @Override
            public void run() {
                LocalAdbClient.RawStreamSession s = session;
                if (!active || s == null || s.isClosed()) {
                    return;
                }
                try {
                    s.writeRaw(keyReport(modifiers, hidUsage));
                    Thread.sleep(28L);
                    s.writeRaw(keyReport(0, 0));
                } catch (Exception e) {
                    handleWriteError(e);
                }
            }
        });
    }

    private static byte[] mouseReport(int buttons, int dx, int dy, int wheel) {
        return new byte[]{
                REPORT_ID_MOUSE,
                (byte) (buttons & 0x07),
                (byte) dx,
                (byte) dy,
                (byte) wheel,
                0, 0, 0, 0
        };
    }

    private static byte[] keyReport(int modifiers, int hidUsage) {
        return new byte[]{
                REPORT_ID_KEYBOARD,
                (byte) (modifiers & 0xFF),
                0,
                (byte) (hidUsage & 0xFF),
                0, 0, 0, 0, 0
        };
    }

    private void scheduleFlushLocked() {
        if (flushScheduled) {
            return;
        }
        flushScheduled = true;
        ioExecutor.execute(new Runnable() {
            @Override
            public void run() {
                flushPending();
            }
        });
    }

    private void flushPending() {
        while (active) {
            int dx;
            int dy;
            int wheel;
            int buttons;
            synchronized (reportLock) {
                dx = clampByte(pendingDx);
                dy = clampByte(pendingDy);
                wheel = clampByte(pendingWheel);
                pendingDx -= dx;
                pendingDy -= dy;
                pendingWheel -= wheel;
                buttons = currentButtons & 0x07;
                if (dx == 0 && dy == 0 && wheel == 0) {
                    // Still send button state update once, then clear flag
                    flushScheduled = false;
                    LocalAdbClient.RawStreamSession s = session;
                    if (s != null && !s.isClosed()) {
                        try {
                            s.writeRaw(mouseReport(buttons, 0, 0, 0));
                        } catch (Exception e) {
                            handleWriteError(e);
                        }
                    }
                    return;
                }
            }
            LocalAdbClient.RawStreamSession s = session;
            if (s == null || s.isClosed()) {
                synchronized (reportLock) {
                    flushScheduled = false;
                }
                return;
            }
            try {
                s.writeRaw(mouseReport(buttons, dx, dy, wheel));
            } catch (Exception e) {
                synchronized (reportLock) {
                    flushScheduled = false;
                }
                handleWriteError(e);
                return;
            }
            synchronized (reportLock) {
                if (pendingDx == 0 && pendingDy == 0 && pendingWheel == 0) {
                    flushScheduled = false;
                    return;
                }
            }
        }
    }

    private static int clampByte(int v) {
        if (v > 127) {
            return 127;
        }
        if (v < -127) {
            return -127;
        }
        return v;
    }

    private void handleWriteError(Exception e) {
        Log.w(TAG, "USB HID write error: " + e.getMessage());
        LocalAdbClient.RawStreamSession old = session;
        session = null;
        if (old != null) {
            old.close();
        }
        if (active) {
            postStatus(false, true, "HID 连接中断（请确认已切到 USB-C 模式并连接电脑）");
        }
    }

    private void connectInternal() {
        try {
            int port = resolvePort(1500);
            if (port <= 0) {
                postStatus(false, true, "本机无线 ADB 未就绪，请先在顶栏完成配对");
                return;
            }

            // 1. Ensure adbd is running as uid=0 (Q-HEN Android 15 has ro.debuggable=1)
            LocalAdbClient.ShellResult idRes = LocalAdbClient.runShellBestEffort(appContext, port, "id -u", 3000);
            if (!idRes.ok) {
                postStatus(false, true, "本机无线 ADB 未授权，请先在顶栏完成配对");
                return;
            }
            if (!"0".equals(idRes.output != null ? idRes.output.trim() : "")) {
                postStatus(false, false, "正在通过本机 ADB 获取 Root 权限...");
                LocalAdbClient.requestRoot(appContext, port);
                portProvider.requestRediscover();
                Thread.sleep(1200L);
                port = resolvePort(3500);
                if (port <= 0) {
                    postStatus(false, true, "切换 ADB Root 后等待端口超时，请重试");
                    return;
                }
            }

            if (!active) {
                return;
            }

            // 2. Ensure /dev/hidg0 is mounted on /config/usb_gadget/g1
            postStatus(false, false, "正在挂载 USB HID 触控板设备...");
            LocalAdbClient.ShellResult setupRes = LocalAdbClient.runShellBestEffort(
                    appContext, port, SETUP_HID_CMD, 6000);
            if (!setupRes.ok || setupRes.output == null || !setupRes.output.contains("HID_OK")) {
                postStatus(false, true, "挂载 /dev/hidg0 失败（请确认在下拉栏已开启 USB-C 并连接电脑）");
                return;
            }

            if (!active) {
                return;
            }

            // 3. Open persistent raw stream to /dev/hidg0
            LocalAdbClient.RawStreamSession s = LocalAdbClient.openRawStream(appContext, port, "exec:cat > /dev/hidg0");
            if (!active) {
                s.close();
                return;
            }
            session = s;
            postStatus(true, false, "已就绪 • USB 触控板 + 快捷键盘已连接电脑");
        } catch (Exception e) {
            Log.w(TAG, "Failed to initialize USB HID touchpad", e);
            if (active) {
                postStatus(false, true, "启动失败：" + e.getMessage());
            }
        }
    }

    private int resolvePort(int waitMs) {
        long deadline = android.os.SystemClock.uptimeMillis() + waitMs;
        while (active) {
            int p = portProvider.getPort();
            if (p > 0) {
                return p;
            }
            if (android.os.SystemClock.uptimeMillis() >= deadline) {
                return -1;
            }
            try {
                Thread.sleep(150L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return -1;
            }
        }
        return -1;
    }

    private void postStatus(final boolean ready, final boolean error, final String text) {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (statusListener != null) {
                    statusListener.onStatus(ready, error, text);
                }
            }
        });
    }
}
