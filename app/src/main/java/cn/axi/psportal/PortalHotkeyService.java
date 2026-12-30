package cn.axi.psportal;

import android.accessibilityservice.AccessibilityService;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.media.AudioManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;

/**
 * Lightweight AccessibilityService for PlayStation Portal:
 * 1. Pressing Volume Up + Volume Down simultaneously from any screen opens PortalLauncherActivity
 *    without nudging or sticking volume (uses a short 110ms chord window and AudioManager for single presses).
 * 2. Automatically re-enables Android 13 native Wireless Debugging (adb_wifi_enabled) when Wi-Fi connects
 *    if WRITE_SECURE_SETTINGS has been granted and auto_wifi_adb is enabled.
 * 3. Provides one-tap screen lock via GLOBAL_ACTION_LOCK_SCREEN.
 */
public final class PortalHotkeyService extends AccessibilityService {
    private static final String TAG = "PortalHotkey";
    private static final long STALE_KEY_TIMEOUT_MS = 3000L;
    private static final long LAUNCH_COOLDOWN_MS = 500L;
    private static final long CHORD_WINDOW_MS = 110L;
    private static final long VOLUME_REPEAT_INTERVAL_MS = 85L;
    private static final long WIFI_ADB_DELAY_MS = 1800L;

    private static volatile PortalHotkeyService sInstance;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private AudioManager audioManager;
    private ConnectivityManager connectivityManager;
    private ConnectivityManager.NetworkCallback wifiCallback;
    private PortalQuickMenuOverlay quickMenuOverlay;

    private boolean volUpDown;
    private boolean volDownDown;
    private long volUpDownAtMs;
    private long volDownDownAtMs;
    private boolean comboActive;
    private int pendingSingleKey;
    private boolean repeatingSingleKey;
    private long lastLaunchAtMs;

    private final Runnable ensureWifiAdbRunnable = new Runnable() {
        @Override
        public void run() {
            ensureWifiAdbEnabledNow("wifi_connected");
        }
    };

    private final Runnable volumeRepeatRunnable = new Runnable() {
        @Override
        public void run() {
            if (comboActive || !repeatingSingleKey || pendingSingleKey == 0) {
                return;
            }
            if ((pendingSingleKey == KeyEvent.KEYCODE_VOLUME_UP && !volUpDown)
                    || (pendingSingleKey == KeyEvent.KEYCODE_VOLUME_DOWN && !volDownDown)) {
                stopVolumeRepeat();
                return;
            }
            adjustVolumeOnce(pendingSingleKey);
            mainHandler.postDelayed(this, VOLUME_REPEAT_INTERVAL_MS);
        }
    };

    private final Runnable singleKeyHoldRunnable = new Runnable() {
        @Override
        public void run() {
            if (comboActive || pendingSingleKey == 0) {
                return;
            }
            if ((pendingSingleKey == KeyEvent.KEYCODE_VOLUME_UP && !volUpDown)
                    || (pendingSingleKey == KeyEvent.KEYCODE_VOLUME_DOWN && !volDownDown)) {
                pendingSingleKey = 0;
                return;
            }
            repeatingSingleKey = true;
            adjustVolumeOnce(pendingSingleKey);
            mainHandler.postDelayed(volumeRepeatRunnable, VOLUME_REPEAT_INTERVAL_MS);
        }
    };

    static boolean lockScreen() {
        PortalHotkeyService service = sInstance;
        if (service == null) {
            return false;
        }
        return service.performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN);
    }

    static boolean performBackAction() {
        PortalHotkeyService service = sInstance;
        if (service == null) {
            return false;
        }
        return service.performGlobalAction(GLOBAL_ACTION_BACK);
    }

    static boolean isServiceRunning() {
        return sInstance != null;
    }

    static boolean openQuickMenu() {
        PortalHotkeyService service = sInstance;
        if (service == null || service.quickMenuOverlay == null) {
            return false;
        }
        service.quickMenuOverlay.show();
        return true;
    }

    static void notifyForegroundPackage(String packageName) {
        PortalHotkeyService service = sInstance;
        if (service != null && service.quickMenuOverlay != null) {
            service.quickMenuOverlay.onForegroundPackageChanged(packageName);
        }
    }

    void openConsoleActivity() {
        launchConsole(SystemClock.uptimeMillis());
    }

    void openWifiManager() {
        Intent intent = new Intent(this, PortalLauncherActivity.class);
        intent.putExtra(PortalLauncherActivity.EXTRA_OPEN_WIFI_MODAL, true);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        try {
            startActivity(intent);
            Log.i(TAG, "Launched PortalLauncherActivity (Wi-Fi modal)");
        } catch (ActivityNotFoundException | SecurityException e) {
            Log.w(TAG, "Failed to launch PortalLauncherActivity for Wi-Fi modal", e);
        }
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        sInstance = this;
        audioManager = (AudioManager) getSystemService(AUDIO_SERVICE);
        resetState();
        registerWifiCallback();
        scheduleEnsureWifiAdb();
        quickMenuOverlay = new PortalQuickMenuOverlay(this);
        quickMenuOverlay.attach();
        Log.i(TAG, "PortalHotkeyService connected (Vol+ + Vol- -> PortalLauncherActivity, chord=" + CHORD_WINDOW_MS + "ms, QuickMenu overlay active)");
    }

    @Override
    public boolean onUnbind(Intent intent) {
        cleanup();
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        cleanup();
        super.onDestroy();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null || quickMenuOverlay == null) {
            return;
        }
        if (event.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            CharSequence pkg = event.getPackageName();
            if (pkg != null) {
                quickMenuOverlay.onForegroundPackageChanged(pkg.toString());
            }
        }
    }

    @Override
    public void onInterrupt() {
        resetState();
    }

    @Override
    protected boolean onKeyEvent(KeyEvent event) {
        if (event == null) {
            return false;
        }
        int keyCode = event.getKeyCode();
        if (keyCode != KeyEvent.KEYCODE_VOLUME_UP && keyCode != KeyEvent.KEYCODE_VOLUME_DOWN) {
            return false;
        }

        long now = SystemClock.uptimeMillis();
        if (volUpDown && now - volUpDownAtMs > STALE_KEY_TIMEOUT_MS) {
            volUpDown = false;
        }
        if (volDownDown && now - volDownDownAtMs > STALE_KEY_TIMEOUT_MS) {
            volDownDown = false;
        }

        int action = event.getAction();
        if (action == KeyEvent.ACTION_DOWN) {
            if (event.getRepeatCount() > 0) {
                return true;
            }

            if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
                volUpDown = true;
                volUpDownAtMs = now;
            } else {
                volDownDown = true;
                volDownDownAtMs = now;
            }

            if (volUpDown && volDownDown) {
                stopVolumeRepeat();
                pendingSingleKey = 0;
                if (!comboActive) {
                    comboActive = true;
                    if (quickMenuOverlay != null && quickMenuOverlay.isVisible()) {
                        quickMenuOverlay.dismiss();
                    }
                    launchConsole(now);
                }
                return true;
            }

            if (!comboActive) {
                stopVolumeRepeat();
                pendingSingleKey = keyCode;
                mainHandler.postDelayed(singleKeyHoldRunnable, CHORD_WINDOW_MS);
            }
            return true;
        }

        if (action == KeyEvent.ACTION_UP) {
            if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
                volUpDown = false;
            } else {
                volDownDown = false;
            }

            if (comboActive) {
                stopVolumeRepeat();
                pendingSingleKey = 0;
                if (!volUpDown && !volDownDown) {
                    comboActive = false;
                }
                return true;
            }

            if (pendingSingleKey == keyCode) {
                boolean alreadyRepeated = repeatingSingleKey;
                stopVolumeRepeat();
                pendingSingleKey = 0;
                if (!alreadyRepeated) {
                    adjustVolumeOnce(keyCode);
                }
            }
            return true;
        }

        return true;
    }

    private void adjustVolumeOnce(int keyCode) {
        if (audioManager == null) {
            audioManager = (AudioManager) getSystemService(AUDIO_SERVICE);
        }
        if (audioManager == null) {
            return;
        }
        int direction = (keyCode == KeyEvent.KEYCODE_VOLUME_UP)
                ? AudioManager.ADJUST_RAISE
                : AudioManager.ADJUST_LOWER;
        try {
            audioManager.adjustSuggestedStreamVolume(
                    direction,
                    AudioManager.USE_DEFAULT_STREAM_TYPE,
                    AudioManager.FLAG_SHOW_UI);
        } catch (Exception e) {
            Log.w(TAG, "adjustSuggestedStreamVolume failed", e);
        }
    }

    private void stopVolumeRepeat() {
        mainHandler.removeCallbacks(singleKeyHoldRunnable);
        mainHandler.removeCallbacks(volumeRepeatRunnable);
        repeatingSingleKey = false;
    }

    private void registerWifiCallback() {
        connectivityManager = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
        if (connectivityManager == null || wifiCallback != null) {
            return;
        }
        NetworkRequest request = new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build();
        wifiCallback = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(Network network) {
                scheduleEnsureWifiAdb();
            }
        };
        try {
            connectivityManager.registerNetworkCallback(request, wifiCallback);
        } catch (Exception e) {
            Log.w(TAG, "Failed to register Wi-Fi callback", e);
            wifiCallback = null;
        }
    }

    private void scheduleEnsureWifiAdb() {
        mainHandler.removeCallbacks(ensureWifiAdbRunnable);
        mainHandler.postDelayed(ensureWifiAdbRunnable, WIFI_ADB_DELAY_MS);
    }

    private void ensureWifiAdbEnabledNow(String reason) {
        if (!PortalPrefs.isAutoWifiAdbEnabled(this)) {
            return;
        }
        if (!PortalSystemHelper.hasWriteSecureSettings(this)) {
            return;
        }
        if (!PortalSystemHelper.isWifiConnected(this)) {
            return;
        }
        if (PortalSystemHelper.isWifiAdbEnabled(this)) {
            return;
        }
        boolean ok = PortalSystemHelper.setWifiAdbEnabled(this, true);
        Log.i(TAG, "Auto-enabled wireless ADB (" + reason + ") -> " + ok);
    }

    private void launchConsole(long now) {
        if (now - lastLaunchAtMs < LAUNCH_COOLDOWN_MS) {
            return;
        }
        lastLaunchAtMs = now;

        Intent intent = new Intent(this, PortalLauncherActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        try {
            startActivity(intent);
            Log.i(TAG, "Launched PortalLauncherActivity");
        } catch (ActivityNotFoundException | SecurityException e) {
            Log.w(TAG, "Failed to launch PortalLauncherActivity", e);
        }
    }

    private void cleanup() {
        mainHandler.removeCallbacks(ensureWifiAdbRunnable);
        stopVolumeRepeat();
        if (quickMenuOverlay != null) {
            quickMenuOverlay.destroy();
            quickMenuOverlay = null;
        }
        if (connectivityManager != null && wifiCallback != null) {
            try {
                connectivityManager.unregisterNetworkCallback(wifiCallback);
            } catch (Exception ignored) {
            }
            wifiCallback = null;
        }
        if (sInstance == this) {
            sInstance = null;
        }
        resetState();
    }

    private void resetState() {
        stopVolumeRepeat();
        volUpDown = false;
        volDownDown = false;
        volUpDownAtMs = 0L;
        volDownDownAtMs = 0L;
        comboActive = false;
        pendingSingleKey = 0;
    }
}
