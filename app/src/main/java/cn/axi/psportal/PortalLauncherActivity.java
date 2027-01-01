package cn.axi.psportal;

import android.Manifest;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.ViewParent;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.net.InetAddress;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Lightweight PS Portal mini launcher, real-time running-process manager (via loopback ADB-TLS),
 * and quick system console. Zero external dependencies, full DualSense + touch support.
 */
public final class PortalLauncherActivity extends Activity {
    private static final String TAG = "PortalConsole";
    private static final String ADB_TLS_SERVICE_TYPE = "_adb-tls-connect._tcp.";
    private static final String EXTRA_TRIGGER_TCP_PAIR = "trigger_tcp_pair";
    static final String EXTRA_OPEN_WIFI_MODAL = "open_wifi_modal";
    static final String EXTRA_OPEN_TOUCHPAD_MODAL = "open_touchpad_modal";
    private static final long DOUBLE_BACK_MS = 2000L;
    private static final long STATUS_CLOCK_INTERVAL_MS = 15_000L;

    private static final int COLOR_BG = Color.parseColor("#101114");
    private static final int COLOR_PANEL = Color.parseColor("#11FFFFFF");
    private static final int COLOR_CARD = Color.parseColor("#13FFFFFF");
    private static final int COLOR_CARD_FOCUSED = Color.parseColor("#26FFFFFF");
    private static final int COLOR_BORDER = Color.parseColor("#22FFFFFF");
    private static final int COLOR_BORDER_FOCUSED = Color.parseColor("#FFFFFF");
    private static final int COLOR_TEXT_PRIMARY = Color.parseColor("#F5F6F8");
    private static final int COLOR_TEXT_SECONDARY = Color.parseColor("#9297A3");
    private static final int COLOR_TEXT_TERTIARY = Color.parseColor("#6B707D");
    private static final int COLOR_ACCENT_GREEN = Color.parseColor("#34D399");
    private static final int COLOR_ACCENT_RED = Color.parseColor("#F87171");
    private static final int COLOR_ACCENT_RED_BG = Color.parseColor("#20EF4444");
    private static final int COLOR_ACCENT_RED_BG_FOCUSED = Color.parseColor("#52EF4444");
    private static final int COLOR_ACCENT_BLUE_BG = Color.parseColor("#1EFFFFFF");

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService adbExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService wifiExecutor = Executors.newSingleThreadExecutor();
    private final SimpleDateFormat clockFormat = new SimpleDateFormat("HH:mm", Locale.getDefault());

    private List<PortalSystemHelper.AppEntry> allUserApps = new ArrayList<>();
    private Set<String> runningPackages = new HashSet<>();
    private boolean localAdbAuthorized;
    private PortalSystemHelper.AppEntry focusedApp;
    private boolean focusedInRunningRow;
    private PortalSystemHelper.AppEntry pendingUninstallApp;

    private TextView adbStatusView;
    private int adbStatusPillBgColor = COLOR_PANEL;
    private TextView storageStatusView;
    private PortalQuickMenuOverlay.WifiIconView headerWifiIcon;
    private TextView headerBatteryText;
    private PortalQuickMenuOverlay.BatteryIconView headerBatteryIcon;
    private TextView headerClockView;
    private TextView runningSectionTitle;
    private TextView sortAppsLabel;
    private LinearLayout recentRow;
    private LinearLayout appGridContainer;
    private TextView bannerView;
    private FrameLayout uninstallOverlay;
    private FrameLayout uninstallIconSlot;
    private TextView uninstallTitleView;
    private TextView uninstallSubView;
    private TextView uninstallCancelBtn;
    private TextView uninstallConfirmBtn;
    private FrameLayout installOverlay;
    private ImageView installQrView;
    private TextView installUrlView;
    private TextView installStatusView;
    private TextView installCloseBtn;
    private PortalApkWebServer apkWebServer;
    private FrameLayout wifiOverlay;
    private LinearLayout wifiDialogCard;
    private LinearLayout wifiListPanel;
    private LinearLayout wifiPasswordPanel;
    private TextView wifiSummaryView;
    private TextView wifiStatusView;
    private TextView wifiScanBtn;
    private TextView wifiCloseBtn;
    private LinearLayout wifiListContainer;
    private TextView wifiPwdTitleView;
    private TextView wifiPwdSubView;
    private EditText wifiPwdInput;
    private TextView wifiPwdToggleBtn;
    private TextView wifiPwdBackBtn;
    private TextView wifiPwdConnectBtn;
    private PortalWifiCli.WifiEntry pendingWifiEntry;
    private boolean wifiPasswordVisible;
    private boolean wifiScanning;
    private boolean wifiActionPending;
    private boolean wifiPendingAutoScan;
    private String wifiConnectingTargetSsid;
    private int wifiPollRemaining;
    private FrameLayout quickMenuHost;
    private PortalQuickMenuOverlay embeddedQuickMenu;
    private FrameLayout pairingOverlay;
    private TextView pairingPortBadge;
    private TextView pairingStatusView;
    private EditText pairingPortInput;
    private EditText pairingCodeInput;
    private TextView pairingNotifBtn;
    private TextView pairingSettingsBtn;
    private TextView pairingSubmitBtn;
    private TextView pairingCloseBtn;
    private boolean pairingInProgress;
    private boolean pairingAutoOpenDevSettings;
    private boolean pairingResultReceiverRegistered;
    private FrameLayout touchpadOverlay;
    private UsbTouchpadView usbTouchpadView;
    private TextView touchpadStatusPill;
    private TextView touchpadSensBtn;
    private UsbHidTouchpadBridge usbHidBridge;
    private int touchpadHeldButtons;
    private static final float[] TOUCHPAD_SENS_STEPS = new float[]{1.0f, 1.5f, 2.0f, 2.5f};
    private int touchpadSensIndex = 1;
    private static final int REQ_POST_NOTIFICATIONS = 4101;

    private final BroadcastReceiver pairingResultReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null) {
                return;
            }
            boolean ok = intent.getBooleanExtra(AdbPairingNotificationHelper.EXTRA_SUCCESS, false);
            String msg = intent.getStringExtra(AdbPairingNotificationHelper.EXTRA_MESSAGE);
            pairingInProgress = false;
            if (isPairingModalVisible()) {
                setPairingStatus(msg != null ? msg : (ok ? "配对成功" : "配对失败"), !ok, ok);
                updatePairingActionState();
            }
            showBanner(msg != null ? msg : (ok ? "无线调试配对成功" : "无线调试配对失败"), !ok);
            if (ok) {
                adbPortRediscoverAttempts = 0;
                restartNsdDiscovery();
                mainHandler.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        refreshAll(false);
                        if (isPairingModalVisible()) {
                            hidePairingModal();
                        }
                    }
                }, 900L);
            }
        }
    };

    private NsdManager nsdManager;
    private NsdManager.DiscoveryListener nsdListener;
    private boolean nsdDiscovering;
    private int discoveredTlsPort = -1;
    private int adbPortRediscoverAttempts;
    private long lastBackPressAtMs;
    private float edgeDownX;
    private float edgeDownY;
    private boolean edgeSwipeCandidate;

    private final Runnable rediscoverTlsPortRunnable = new Runnable() {
        @Override
        public void run() {
            if (isFinishing() || isDestroyed()) {
                return;
            }
            restartNsdDiscovery();
            refreshRunningPackagesAsync(false);
        }
    };

    private final Runnable hideBannerRunnable = new Runnable() {
        @Override
        public void run() {
            if (bannerView != null) {
                bannerView.setVisibility(View.GONE);
            }
        }
    };

    private final Runnable periodicStatusRunnable = new Runnable() {
        @Override
        public void run() {
            updateTopStatus();
            mainHandler.postDelayed(this, STATUS_CLOCK_INTERVAL_MS);
        }
    };

    private final Runnable wifiPollConnectRunnable = new Runnable() {
        @Override
        public void run() {
            pollWifiConnectProgress();
        }
    };

    private final PortalSystemHelper.UsbModeStateListener usbModeStateListener =
            new PortalSystemHelper.UsbModeStateListener() {
                @Override
                public void onUsbModeStateChanged() {
                    if (!isFinishing() && !isDestroyed()) {
                        updateTopStatus();
                    }
                }
            };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        nsdManager = (NsdManager) getSystemService(NSD_SERVICE);
        View root = buildRootView();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            root.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
                @Override
                public void onLayoutChange(View v, int left, int top, int right, int bottom,
                                           int oldLeft, int oldTop, int oldRight, int oldBottom) {
                    int w = right - left;
                    int h = bottom - top;
                    if (w > 0 && h > 0) {
                        v.setSystemGestureExclusionRects(java.util.Collections.singletonList(
                                new android.graphics.Rect(Math.max(0, w - dp(48)), 0, w, Math.min(h, dp(196)))));
                    }
                }
            });
        }
        setContentView(root);
        initLocalAdbKeyAsync(getIntent());
        handleOpenWifiExtra(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        initLocalAdbKeyAsync(intent);
        refreshAll(false);
        handleOpenWifiExtra(intent);
    }

    @Override
    protected void onResume() {
        super.onResume();
        adbPortRediscoverAttempts = 0;
        registerPairingResultReceiver();
        PortalSystemHelper.addUsbModeStateListener(usbModeStateListener);
        PortalHotkeyService.notifyForegroundPackage(getPackageName());
        PortalSystemHelper.restoreBootState(this, "activity_resume");
        refreshAll(false);
        startNsdDiscovery();
        mainHandler.removeCallbacks(periodicStatusRunnable);
        mainHandler.postDelayed(periodicStatusRunnable, STATUS_CLOCK_INTERVAL_MS);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            updateTopStatus();
            if (PortalSystemHelper.isWifiAdbEnabled(this)) {
                if (!nsdDiscovering) {
                    startNsdDiscovery();
                }
                refreshRunningPackagesAsync(false);
            } else if (localAdbAuthorized) {
                localAdbAuthorized = false;
                runningPackages.clear();
                populateRunningRow();
                populateAppGrid();
            }
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        unregisterPairingResultReceiver();
        PortalSystemHelper.removeUsbModeStateListener(usbModeStateListener);
        if (embeddedQuickMenu != null && embeddedQuickMenu.isVisible()) {
            embeddedQuickMenu.dismissImmediate();
        }
        stopNsdDiscovery();
        mainHandler.removeCallbacks(rediscoverTlsPortRunnable);
        mainHandler.removeCallbacks(periodicStatusRunnable);
    }

    @Override
    protected void onDestroy() {
        unregisterPairingResultReceiver();
        AdbPairingNotificationHelper.setPortListener(null);
        PortalSystemHelper.removeUsbModeStateListener(usbModeStateListener);
        if (embeddedQuickMenu != null) {
            embeddedQuickMenu.destroy();
        }
        if (usbHidBridge != null) {
            usbHidBridge.destroy();
            usbHidBridge = null;
        }
        stopApkWebServer();
        stopNsdDiscovery();
        mainHandler.removeCallbacksAndMessages(null);
        adbExecutor.shutdownNow();
        wifiExecutor.shutdownNow();
        super.onDestroy();
    }

    private void registerPairingResultReceiver() {
        if (pairingResultReceiverRegistered) {
            return;
        }
        IntentFilter filter = new IntentFilter(AdbPairingNotificationHelper.ACTION_PAIRING_RESULT);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(pairingResultReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(pairingResultReceiver, filter);
        }
        pairingResultReceiverRegistered = true;
    }

    private void unregisterPairingResultReceiver() {
        if (!pairingResultReceiverRegistered) {
            return;
        }
        try {
            unregisterReceiver(pairingResultReceiver);
        } catch (Exception ignored) {
        }
        pairingResultReceiverRegistered = false;
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_POST_NOTIFICATIONS) {
            boolean granted = grantResults != null && grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            boolean shouldOpenDev = pairingAutoOpenDevSettings;
            pairingAutoOpenDevSettings = false;
            if (granted) {
                startNotificationPairingNow(shouldOpenDev);
            } else {
                setPairingStatus("未授予通知权限，请改用下方手动输入端口和配对码", true, false);
                showBanner("未授予通知权限，可在下方手动输入端口和配对码", true);
            }
        }
    }

    private boolean isEmbeddedQuickMenuVisible() {
        return embeddedQuickMenu != null && embeddedQuickMenu.isVisible();
    }

    private void openQuickMenu() {
        if (PortalHotkeyService.openQuickMenu()) {
            return;
        }
        if (embeddedQuickMenu != null) {
            embeddedQuickMenu.show();
        }
    }

    @Override
    public boolean dispatchTouchEvent(android.view.MotionEvent ev) {
        if (ev != null && !isUninstallModalVisible() && !isInstallModalVisible()
                && !isWifiModalVisible() && !isPairingModalVisible()
                && !isTouchpadModalVisible() && !isEmbeddedQuickMenuVisible()) {
            int action = ev.getActionMasked();
            if (action == android.view.MotionEvent.ACTION_DOWN) {
                int screenW = getResources().getDisplayMetrics().widthPixels;
                float x = ev.getRawX();
                float y = ev.getRawY();
                edgeSwipeCandidate = (x >= screenW - dp(72)) && (y <= dp(200));
                edgeDownX = x;
                edgeDownY = y;
            } else if (action == android.view.MotionEvent.ACTION_MOVE && edgeSwipeCandidate) {
                float dx = edgeDownX - ev.getRawX();
                float dy = Math.abs(ev.getRawY() - edgeDownY);
                if (dx >= dp(40) && dx > dy * 1.3f) {
                    edgeSwipeCandidate = false;
                    openQuickMenu();
                    return true;
                }
            } else if (action == android.view.MotionEvent.ACTION_UP
                    || action == android.view.MotionEvent.ACTION_CANCEL) {
                edgeSwipeCandidate = false;
            }
        }
        return super.dispatchTouchEvent(ev);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (isEmbeddedQuickMenuVisible()) {
            if (embeddedQuickMenu.handleEmbeddedKeyEvent(event)) {
                return true;
            }
            return super.dispatchKeyEvent(event);
        }
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            int code = event.getKeyCode();
            if (isTouchpadModalVisible()) {
                if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_BUTTON_B) {
                    hideTouchpadModal();
                    return true;
                }
                return super.dispatchKeyEvent(event);
            }
            if (isPairingModalVisible()) {
                if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_BUTTON_B) {
                    hidePairingModal();
                    return true;
                }
                if (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN
                        || code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    View focused = getCurrentFocus();
                    if (focused == null || !isViewDescendant(focused, pairingOverlay)) {
                        requestDefaultPairingFocus();
                        return true;
                    }
                    if ((focused == pairingPortInput || focused == pairingCodeInput)
                            && (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT)) {
                        return super.dispatchKeyEvent(event);
                    }
                    int dir = code == KeyEvent.KEYCODE_DPAD_UP ? View.FOCUS_UP
                            : (code == KeyEvent.KEYCODE_DPAD_DOWN ? View.FOCUS_DOWN
                            : (code == KeyEvent.KEYCODE_DPAD_LEFT ? View.FOCUS_LEFT : View.FOCUS_RIGHT));
                    View next = focused.focusSearch(dir);
                    if (next == null || !isViewDescendant(next, pairingOverlay)) {
                        return true;
                    }
                }
                return super.dispatchKeyEvent(event);
            }
            if (isWifiModalVisible()) {
                if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_BUTTON_B) {
                    if (isWifiPasswordPanelVisible()) {
                        showWifiListPanel(true);
                    } else {
                        hideWifiModal();
                    }
                    return true;
                }
                if (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN
                        || code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    View focused = getCurrentFocus();
                    if (focused == null || !isViewDescendant(focused, wifiOverlay)) {
                        requestDefaultWifiFocus();
                        return true;
                    }
                    if (focused == wifiPwdInput && (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT)) {
                        return super.dispatchKeyEvent(event);
                    }
                    int dir = code == KeyEvent.KEYCODE_DPAD_UP ? View.FOCUS_UP
                            : (code == KeyEvent.KEYCODE_DPAD_DOWN ? View.FOCUS_DOWN
                            : (code == KeyEvent.KEYCODE_DPAD_LEFT ? View.FOCUS_LEFT : View.FOCUS_RIGHT));
                    View next = focused.focusSearch(dir);
                    if (next == null || !isViewDescendant(next, wifiOverlay)) {
                        return true;
                    }
                }
                return super.dispatchKeyEvent(event);
            }
            if (isInstallModalVisible()) {
                if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_BUTTON_B) {
                    hideInstallModal();
                    return true;
                }
                if (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN
                        || code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    return true;
                }
                return super.dispatchKeyEvent(event);
            }
            if (isUninstallModalVisible()) {
                if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_BUTTON_B) {
                    hideUninstallModal();
                    return true;
                }
                if (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN) {
                    return true;
                }
                return super.dispatchKeyEvent(event);
            }
            if (code == KeyEvent.KEYCODE_BUTTON_X) {
                if (focusedApp != null) {
                    if (focusedInRunningRow) {
                        stopSingleApp(focusedApp);
                    } else {
                        showUninstallModal(focusedApp);
                    }
                    return true;
                }
            } else if (code == KeyEvent.KEYCODE_BUTTON_Y) {
                stopAllApps();
                return true;
            } else if (code == KeyEvent.KEYCODE_BUTTON_L1 || code == KeyEvent.KEYCODE_BUTTON_R1) {
                refreshAll(true);
                return true;
            } else if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_BUTTON_B) {
                handleBackPress();
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    private void initLocalAdbKeyAsync(final Intent intent) {
        final boolean triggerPair = intent != null && intent.getBooleanExtra(EXTRA_TRIGGER_TCP_PAIR, false);
        adbExecutor.execute(new Runnable() {
            @Override
            public void run() {
                LocalAdbClient.ensureAndLogPublicKey(PortalLauncherActivity.this);
                if (triggerPair) {
                    LocalAdbClient.triggerTcp5555PublicKeyRegistration(PortalLauncherActivity.this, 5555);
                }
            }
        });
    }

    private void handleBackPress() {
        long now = SystemClock.uptimeMillis();
        if (now - lastBackPressAtMs <= DOUBLE_BACK_MS) {
            lastBackPressAtMs = 0L;
            PortalSystemHelper.launchStockHome(this);
            return;
        }
        lastBackPressAtMs = now;
        showBanner("再按一次返回 PS Portal 原生界面", false);
    }

    private View buildRootView() {
        FrameLayout root = new FrameLayout(this);
        root.setBackground(LiquidGlassDrawable.ambientBackdrop());

        LinearLayout mainColumn = new LinearLayout(this);
        mainColumn.setOrientation(LinearLayout.VERTICAL);
        mainColumn.setPadding(dp(24), dp(18), dp(24), dp(14));

        // 1. Top Header Bar
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(0, 0, 0, dp(12));

        Drawable selfIcon = null;
        try {
            selfIcon = getPackageManager().getApplicationIcon(getPackageName());
        } catch (Exception ignored) {
        }
        if (selfIcon != null) {
            View brandIcon = createRoundedIconView(selfIcon, dp(32), dp(9));
            LinearLayout.LayoutParams brandLp = new LinearLayout.LayoutParams(dp(32), dp(32));
            brandLp.rightMargin = dp(10);
            header.addView(brandIcon, brandLp);
        }

        TextView title = new TextView(this);
        title.setText("Portal 控制台");
        title.setTextColor(COLOR_TEXT_PRIMARY);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        header.addView(title);

        String versionName = "";
        try {
            android.content.pm.PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
            if (pi != null && pi.versionName != null && !pi.versionName.trim().isEmpty()) {
                versionName = "v" + pi.versionName.trim();
            }
        } catch (Exception ignored) {
        }
        if (!versionName.isEmpty()) {
            TextView versionView = new TextView(this);
            versionView.setText(versionName);
            versionView.setTextColor(COLOR_TEXT_SECONDARY);
            versionView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            LinearLayout.LayoutParams verLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            verLp.leftMargin = dp(7);
            verLp.topMargin = dp(5);
            header.addView(versionView, verLp);
        }

        adbStatusView = new TextView(this);
        adbStatusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        adbStatusView.setPadding(dp(12), dp(5), dp(12), dp(5));
        adbStatusView.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (PortalSystemHelper.isUsbModeSwitching()) {
                    return;
                }
                if (PortalSystemHelper.isUsbModeSwitchSupported()
                        && PortalSystemHelper.isUsbDeviceModeEnabled()) {
                    showBanner("正在切回手柄模式...", false);
                    PortalSystemHelper.setUsbDeviceModeAsync(
                            PortalLauncherActivity.this,
                            false,
                            new PortalSystemHelper.UsbModeCallback() {
                                @Override
                                public void onComplete(
                                        boolean ok,
                                        boolean deviceMode,
                                        boolean configured,
                                        String message) {
                                    showBanner(message, !ok);
                                    updateTopStatus();
                                }
                            });
                    updateTopStatus();
                    return;
                }
                showPairingModal();
            }
        });
        adbStatusView.setClickable(true);
        adbStatusView.setFocusable(true);
        adbStatusView.setDefaultFocusHighlightEnabled(false);
        adbStatusView.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override
            public void onFocusChange(View v, boolean hasFocus) {
                v.setBackground(hasFocus
                        ? makeGlassRect(COLOR_CARD_FOCUSED, dp(14), true)
                        : LiquidGlassDrawable.floatingPill(adbStatusPillBgColor, dp(14)));
            }
        });
        LinearLayout.LayoutParams adbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        adbLp.leftMargin = dp(14);
        header.addView(adbStatusView, adbLp);

        View spacer = new View(this);
        header.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        storageStatusView = new TextView(this);
        storageStatusView.setTextColor(COLOR_TEXT_SECONDARY);
        storageStatusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        LinearLayout.LayoutParams storageLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        storageLp.rightMargin = dp(12);
        header.addView(storageStatusView, storageLp);

        // Frosted Liquid Glass status capsule: Wi-Fi icon + Battery % & icon + Clock (tappable for Wi-Fi manager)
        LinearLayout statusCapsule = new LinearLayout(this);
        statusCapsule.setOrientation(LinearLayout.HORIZONTAL);
        statusCapsule.setGravity(Gravity.CENTER_VERTICAL);
        statusCapsule.setPadding(dp(14), dp(7), dp(14), dp(7));
        statusCapsule.setFocusable(true);
        statusCapsule.setClickable(true);
        statusCapsule.setDefaultFocusHighlightEnabled(false);
        statusCapsule.setBackground(LiquidGlassDrawable.floatingPill(Color.parseColor("#16FFFFFF"), dp(18)));
        statusCapsule.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override
            public void onFocusChange(View v, boolean hasFocus) {
                v.setBackground(hasFocus
                        ? makeGlassRect(COLOR_CARD_FOCUSED, dp(18), true)
                        : LiquidGlassDrawable.floatingPill(Color.parseColor("#16FFFFFF"), dp(18)));
            }
        });
        statusCapsule.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showWifiModal();
            }
        });

        headerWifiIcon = new PortalQuickMenuOverlay.WifiIconView(this);
        LinearLayout.LayoutParams wifiLp = new LinearLayout.LayoutParams(dp(18), dp(14));
        wifiLp.rightMargin = dp(12);
        statusCapsule.addView(headerWifiIcon, wifiLp);

        headerBatteryText = new TextView(this);
        headerBatteryText.setTextColor(COLOR_TEXT_PRIMARY);
        headerBatteryText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        headerBatteryText.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams batTextLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        batTextLp.rightMargin = dp(6);
        statusCapsule.addView(headerBatteryText, batTextLp);

        headerBatteryIcon = new PortalQuickMenuOverlay.BatteryIconView(this);
        LinearLayout.LayoutParams batIconLp = new LinearLayout.LayoutParams(dp(24), dp(12));
        batIconLp.rightMargin = dp(14);
        statusCapsule.addView(headerBatteryIcon, batIconLp);

        headerClockView = new TextView(this);
        headerClockView.setTextColor(COLOR_TEXT_PRIMARY);
        headerClockView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        headerClockView.setTypeface(Typeface.DEFAULT_BOLD);
        statusCapsule.addView(headerClockView);

        header.addView(statusCapsule, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        FrameLayout touchpadBtn = createHeaderIconButton(
                PortalQuickMenuOverlay.PsIconView.ICON_TOUCHPAD,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        showTouchpadModal();
                    }
                });
        LinearLayout.LayoutParams tpLp = new LinearLayout.LayoutParams(dp(36), dp(36));
        tpLp.leftMargin = dp(10);
        header.addView(touchpadBtn, tpLp);

        FrameLayout quickMenuBtn = createHeaderIconButton(
                PortalQuickMenuOverlay.PsIconView.ICON_SLIDERS,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        openQuickMenu();
                    }
                });
        LinearLayout.LayoutParams qmLp = new LinearLayout.LayoutParams(dp(36), dp(36));
        qmLp.leftMargin = dp(10);
        header.addView(quickMenuBtn, qmLp);

        mainColumn.addView(header, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 2. Fixed Live Running section header with right-aligned Refresh + "清理全部后台"
        LinearLayout runningHeader = new LinearLayout(this);
        runningHeader.setOrientation(LinearLayout.HORIZONTAL);
        runningHeader.setGravity(Gravity.CENTER_VERTICAL);
        runningHeader.setPadding(0, dp(2), 0, dp(6));

        runningSectionTitle = createSectionTitle("正在运行");
        runningSectionTitle.setPadding(dp(2), 0, 0, 0);
        runningHeader.addView(runningSectionTitle, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout clearAllBtn = new LinearLayout(this);
        clearAllBtn.setOrientation(LinearLayout.HORIZONTAL);
        clearAllBtn.setGravity(Gravity.CENTER_VERTICAL);
        clearAllBtn.setPadding(dp(12), dp(6), dp(14), dp(6));
        clearAllBtn.setFocusable(true);
        clearAllBtn.setClickable(true);
        clearAllBtn.setDefaultFocusHighlightEnabled(false);
        clearAllBtn.setBackground(LiquidGlassDrawable.subtleCard(COLOR_ACCENT_RED_BG, dp(16)));
        clearAllBtn.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override
            public void onFocusChange(View v, boolean hasFocus) {
                v.setBackground(hasFocus
                        ? makeGlassRect(COLOR_ACCENT_RED_BG_FOCUSED, COLOR_ACCENT_RED, dp(16), true)
                        : LiquidGlassDrawable.subtleCard(COLOR_ACCENT_RED_BG, dp(16)));
            }
        });
        clearAllBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                stopAllApps();
            }
        });
        PortalQuickMenuOverlay.PsIconView trashIcon = new PortalQuickMenuOverlay.PsIconView(
                this, PortalQuickMenuOverlay.PsIconView.ICON_TRASH);
        LinearLayout.LayoutParams trashLp = new LinearLayout.LayoutParams(dp(15), dp(15));
        trashLp.rightMargin = dp(6);
        clearAllBtn.addView(trashIcon, trashLp);

        TextView clearAllLabel = new TextView(this);
        clearAllLabel.setText("清理后台");
        clearAllLabel.setTextColor(COLOR_TEXT_PRIMARY);
        clearAllLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        clearAllLabel.setTypeface(Typeface.DEFAULT_BOLD);
        clearAllBtn.addView(clearAllLabel);

        LinearLayout.LayoutParams clearAllLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clearAllLp.rightMargin = dp(8);
        runningHeader.addView(clearAllBtn, clearAllLp);

        FrameLayout refreshIconBtn = createSectionIconButton(
                PortalQuickMenuOverlay.PsIconView.ICON_REFRESH,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        refreshAll(true);
                    }
                });
        runningHeader.addView(refreshIconBtn, new LinearLayout.LayoutParams(dp(32), dp(32)));
        mainColumn.addView(runningHeader, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        HorizontalScrollView recentScroll = new HorizontalScrollView(this);
        recentScroll.setHorizontalScrollBarEnabled(false);
        recentScroll.setFocusable(false);
        recentScroll.setDefaultFocusHighlightEnabled(false);
        recentRow = new LinearLayout(this);
        recentRow.setOrientation(LinearLayout.HORIZONTAL);
        recentRow.setPadding(dp(2), dp(6), dp(2), dp(14));
        recentScroll.addView(recentRow);
        mainColumn.addView(recentScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 3. Fixed All User Apps header with right-aligned Sort + Install pills
        LinearLayout appsHeader = new LinearLayout(this);
        appsHeader.setOrientation(LinearLayout.HORIZONTAL);
        appsHeader.setGravity(Gravity.CENTER_VERTICAL);
        appsHeader.setPadding(0, dp(2), 0, dp(6));

        TextView appsTitle = createSectionTitle("全部应用");
        appsTitle.setPadding(dp(2), 0, 0, 0);
        appsHeader.addView(appsTitle, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout sortBtn = new LinearLayout(this);
        sortBtn.setOrientation(LinearLayout.HORIZONTAL);
        sortBtn.setGravity(Gravity.CENTER_VERTICAL);
        sortBtn.setPadding(dp(12), dp(6), dp(14), dp(6));
        sortBtn.setFocusable(true);
        sortBtn.setClickable(true);
        sortBtn.setDefaultFocusHighlightEnabled(false);
        sortBtn.setBackground(LiquidGlassDrawable.subtleCard(COLOR_CARD, dp(16)));
        sortBtn.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override
            public void onFocusChange(View v, boolean hasFocus) {
                v.setBackground(hasFocus
                        ? makeGlassRect(COLOR_CARD_FOCUSED, dp(16), true)
                        : LiquidGlassDrawable.subtleCard(COLOR_CARD, dp(16)));
            }
        });
        sortBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                cycleAppSortMode();
            }
        });
        PortalQuickMenuOverlay.PsIconView sortIcon = new PortalQuickMenuOverlay.PsIconView(
                this, PortalQuickMenuOverlay.PsIconView.ICON_SORT);
        LinearLayout.LayoutParams sortIconLp = new LinearLayout.LayoutParams(dp(15), dp(15));
        sortIconLp.rightMargin = dp(6);
        sortBtn.addView(sortIcon, sortIconLp);

        sortAppsLabel = new TextView(this);
        sortAppsLabel.setText(PortalPrefs.getAppSortLabel(PortalPrefs.getAppSortMode(this)));
        sortAppsLabel.setTextColor(COLOR_TEXT_PRIMARY);
        sortAppsLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        sortAppsLabel.setTypeface(Typeface.DEFAULT_BOLD);
        sortBtn.addView(sortAppsLabel);

        LinearLayout.LayoutParams sortBtnLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sortBtnLp.rightMargin = dp(8);
        appsHeader.addView(sortBtn, sortBtnLp);

        LinearLayout installBtn = new LinearLayout(this);
        installBtn.setOrientation(LinearLayout.HORIZONTAL);
        installBtn.setGravity(Gravity.CENTER_VERTICAL);
        installBtn.setPadding(dp(12), dp(6), dp(14), dp(6));
        installBtn.setFocusable(true);
        installBtn.setClickable(true);
        installBtn.setDefaultFocusHighlightEnabled(false);
        installBtn.setBackground(LiquidGlassDrawable.subtleCard(COLOR_CARD, dp(16)));
        installBtn.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override
            public void onFocusChange(View v, boolean hasFocus) {
                v.setBackground(hasFocus
                        ? makeGlassRect(COLOR_CARD_FOCUSED, dp(16), true)
                        : LiquidGlassDrawable.subtleCard(COLOR_CARD, dp(16)));
            }
        });
        installBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showInstallModal();
            }
        });
        PortalQuickMenuOverlay.PsIconView plusIcon = new PortalQuickMenuOverlay.PsIconView(
                this, PortalQuickMenuOverlay.PsIconView.ICON_PLUS);
        LinearLayout.LayoutParams plusIconLp = new LinearLayout.LayoutParams(dp(15), dp(15));
        plusIconLp.rightMargin = dp(5);
        installBtn.addView(plusIcon, plusIconLp);

        TextView installLabel = new TextView(this);
        installLabel.setText("安装应用");
        installLabel.setTextColor(COLOR_TEXT_PRIMARY);
        installLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        installLabel.setTypeface(Typeface.DEFAULT_BOLD);
        installBtn.addView(installLabel);

        appsHeader.addView(installBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        mainColumn.addView(appsHeader, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 3b. Independent vertically scrollable All Apps grid
        ScrollView appGridScroll = new ScrollView(this);
        appGridScroll.setVerticalScrollBarEnabled(false);
        appGridScroll.setVerticalFadingEdgeEnabled(true);
        appGridScroll.setFadingEdgeLength(dp(14));
        appGridScroll.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        appGridScroll.setFocusable(false);
        appGridScroll.setDefaultFocusHighlightEnabled(false);

        appGridContainer = new LinearLayout(this);
        appGridContainer.setOrientation(LinearLayout.VERTICAL);
        appGridContainer.setPadding(0, dp(4), 0, dp(16));
        appGridScroll.addView(appGridContainer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        mainColumn.addView(appGridScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // 4. Bottom Controller Hint Bar
        TextView hints = new TextView(this);
        hints.setText("十字键/摇杆 移动   •   ✕ 打开   •   长按或 □ 卸载   •   △ 清后台   •   右上角左滑快捷侧边栏   •   音量+ + 音量- 呼出");
        hints.setTextColor(COLOR_TEXT_SECONDARY);
        hints.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        hints.setGravity(Gravity.CENTER);
        hints.setPadding(0, dp(8), 0, 0);
        mainColumn.addView(hints, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        root.addView(mainColumn, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 5. Embedded Uninstall Confirmation Modal (in-window overlay, immune to PS Portal Dialog issues)
        uninstallOverlay = buildUninstallOverlay();
        root.addView(uninstallOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 5b. Embedded LAN QR APK Installer Modal
        installOverlay = buildInstallOverlay();
        root.addView(installOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 5b2. Embedded Wi-Fi Network Switcher Modal (works even when Sony stock Settings is absent)
        wifiOverlay = buildWifiOverlay();
        root.addView(wifiOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 5b3. Embedded Wireless Debugging Pairing Modal (Android 13+ TLS pairing code)
        pairingOverlay = buildPairingOverlay();
        root.addView(pairingOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 5b4. Embedded Official-Style USB-C PC Touchpad Overlay (/dev/hidg0)
        touchpadOverlay = buildTouchpadOverlay();
        root.addView(touchpadOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 5c. Embedded Quick Menu fallback host (works even when AccessibilityService is unbound / ungranted)
        quickMenuHost = new FrameLayout(this);
        quickMenuHost.setVisibility(View.GONE);
        root.addView(quickMenuHost, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        embeddedQuickMenu = new PortalQuickMenuOverlay(
                this,
                quickMenuHost,
                new PortalQuickMenuOverlay.FallbackCallback() {
                    @Override
                    public void onNotice(String message, boolean isError) {
                        showBanner(message, isError);
                    }

                    @Override
                    public void onStateChanged() {
                        updateTopStatus();
                        refreshRunningPackagesAsync(false);
                    }

                    @Override
                    public void onOpenWifiManager() {
                        showWifiModal();
                    }

                    @Override
                    public void onOpenTouchpad() {
                        showTouchpadModal();
                    }
                });

        // 6. Inline Feedback Banner
        bannerView = new TextView(this);
        bannerView.setTextColor(COLOR_TEXT_PRIMARY);
        bannerView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        bannerView.setTypeface(Typeface.DEFAULT_BOLD);
        bannerView.setPadding(dp(20), dp(10), dp(20), dp(10));
        bannerView.setVisibility(View.GONE);
        FrameLayout.LayoutParams bannerLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        bannerLp.bottomMargin = dp(42);
        root.addView(bannerView, bannerLp);

        return root;
    }

    private TextView createSectionTitle(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(COLOR_TEXT_SECONDARY);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(dp(2), dp(4), 0, dp(2));
        return tv;
    }

    private FrameLayout createHeaderIconButton(int iconType, View.OnClickListener onClick) {
        return createSquareIconButton(iconType, dp(20), dp(18), true, onClick);
    }

    private FrameLayout createSectionIconButton(int iconType, View.OnClickListener onClick) {
        return createSquareIconButton(iconType, dp(16), dp(16), false, onClick);
    }

    private FrameLayout createSquareIconButton(
            int iconType, int iconSizePx, final int radiusPx, final boolean floating, View.OnClickListener onClick) {
        FrameLayout btn = new FrameLayout(this);
        btn.setFocusable(true);
        btn.setClickable(true);
        btn.setDefaultFocusHighlightEnabled(false);
        btn.setBackground(floating
                ? LiquidGlassDrawable.floatingPill(Color.parseColor("#16FFFFFF"), radiusPx)
                : LiquidGlassDrawable.subtleCard(COLOR_CARD, radiusPx));
        btn.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override
            public void onFocusChange(View v, boolean hasFocus) {
                if (hasFocus) {
                    v.setBackground(makeGlassRect(COLOR_CARD_FOCUSED, radiusPx, true));
                } else {
                    v.setBackground(floating
                            ? LiquidGlassDrawable.floatingPill(Color.parseColor("#16FFFFFF"), radiusPx)
                            : LiquidGlassDrawable.subtleCard(COLOR_CARD, radiusPx));
                }
            }
        });
        btn.setOnClickListener(onClick);
        PortalQuickMenuOverlay.PsIconView icon = new PortalQuickMenuOverlay.PsIconView(this, iconType);
        btn.addView(icon, new FrameLayout.LayoutParams(iconSizePx, iconSizePx, Gravity.CENTER));
        return btn;
    }

    private LinearLayout.LayoutParams pillMargins() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(10);
        return lp;
    }

    private TextView createActionPill(String label, final int normalColor, final int focusedColor) {
        final TextView btn = new TextView(this);
        btn.setText(label);
        btn.setTextColor(COLOR_TEXT_PRIMARY);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        btn.setTypeface(Typeface.DEFAULT_BOLD);
        btn.setPadding(dp(14), dp(8), dp(14), dp(8));
        btn.setFocusable(true);
        btn.setFocusableInTouchMode(false);
        btn.setDefaultFocusHighlightEnabled(false);
        btn.setClickable(true);
        btn.setBackground(LiquidGlassDrawable.quietTile(normalColor, dp(18)));
        btn.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override
            public void onFocusChange(View v, boolean hasFocus) {
                focusedApp = null;
                v.setBackground(hasFocus
                        ? makeGlassRect(focusedColor, dp(18), true)
                        : LiquidGlassDrawable.quietTile(normalColor, dp(18)));
            }
        });
        return btn;
    }

    private int getEffectiveTlsPort() {
        if (discoveredTlsPort > 0) {
            return discoveredTlsPort;
        }
        return parsePort(PortalSystemHelper.getSystemProperty("service.adb.tls.port"));
    }

    private void refreshAll(final boolean showFeedback) {
        if (showFeedback) {
            adbPortRediscoverAttempts = 0;
            if (!localAdbAuthorized && PortalSystemHelper.isWifiAdbEnabled(this)) {
                discoveredTlsPort = -1;
                restartNsdDiscovery();
            }
        }
        allUserApps = PortalSystemHelper.loadUserApps(this);
        updateSortButtonLabel();
        updateTopStatus();
        populateRunningRow();
        populateAppGrid();
        refreshRunningPackagesAsync(showFeedback);
    }

    private void updateSortButtonLabel() {
        if (sortAppsLabel != null) {
            sortAppsLabel.setText(PortalPrefs.getAppSortLabel(PortalPrefs.getAppSortMode(this)));
        }
    }

    private void cycleAppSortMode() {
        int next = PortalPrefs.nextAppSortMode(PortalPrefs.getAppSortMode(this));
        PortalPrefs.setAppSortMode(this, next);
        PortalSystemHelper.sortUserApps(allUserApps, next);
        updateSortButtonLabel();
        populateAppGrid();
        showBanner("全部应用已按「" + PortalPrefs.getAppSortLabel(next) + "」排序", false);
    }

    private void refreshRunningPackagesAsync(final boolean showFeedback) {
        final int tlsPort = getEffectiveTlsPort();
        if (tlsPort <= 0) {
            localAdbAuthorized = false;
            runningPackages.clear();
            updateTopStatus();
            populateRunningRow();
            populateAppGrid();
            if (PortalSystemHelper.isWifiAdbEnabled(this) && adbPortRediscoverAttempts < 3) {
                adbPortRediscoverAttempts++;
                mainHandler.removeCallbacks(rediscoverTlsPortRunnable);
                mainHandler.postDelayed(rediscoverTlsPortRunnable, 1200L);
            }
            if (showFeedback) {
                showBanner("无线 ADB 正在重新检测端口...", false);
            }
            return;
        }

        adbExecutor.execute(new Runnable() {
            @Override
            public void run() {
                final Set<String> live = LocalAdbClient.queryRunningPackages(PortalLauncherActivity.this, tlsPort);
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing() || isDestroyed()) {
                            return;
                        }
                        if (live != null) {
                            adbPortRediscoverAttempts = 0;
                            mainHandler.removeCallbacks(rediscoverTlsPortRunnable);
                            localAdbAuthorized = true;
                            runningPackages = live;
                        } else {
                            localAdbAuthorized = false;
                            runningPackages.clear();
                            if (discoveredTlsPort == tlsPort) {
                                discoveredTlsPort = -1;
                            }
                            if (PortalSystemHelper.isWifiAdbEnabled(PortalLauncherActivity.this)
                                    && adbPortRediscoverAttempts < 3) {
                                adbPortRediscoverAttempts++;
                                mainHandler.removeCallbacks(rediscoverTlsPortRunnable);
                                mainHandler.postDelayed(rediscoverTlsPortRunnable, 1200L);
                            }
                        }
                        updateTopStatus();
                        populateRunningRow();
                        populateAppGrid();
                        if (showFeedback) {
                            int runningCount = countRunningUserApps();
                            if (localAdbAuthorized) {
                                showBanner("已刷新：当前有 " + runningCount + " 个第三方应用在后台运行", false);
                            } else {
                                showBanner("端口已变动，正在自动重新检测无线 ADB...", false);
                            }
                        }
                    }
                });
            }
        });
    }

    private int countRunningUserApps() {
        int count = 0;
        for (PortalSystemHelper.AppEntry entry : allUserApps) {
            if (runningPackages.contains(entry.packageName)) {
                count++;
            }
        }
        return count;
    }

    private void updateTopStatus() {
        String ip = PortalSystemHelper.getWifiIpAddress(this);
        boolean wifiAdb = PortalSystemHelper.isWifiAdbEnabled(this);
        int effectiveTlsPort = getEffectiveTlsPort();
        int effectiveTcpPort = parsePort(PortalSystemHelper.getSystemProperty("service.adb.tcp.port"));
        boolean usbSwitching = PortalSystemHelper.isUsbModeSwitching();
        boolean usbDeviceMode = PortalSystemHelper.isUsbModeSwitchSupported()
                && PortalSystemHelper.isUsbDeviceModeEnabled();

        String statusText;
        int badgeBg;
        int badgeText;
        boolean allowTap = !usbSwitching;
        if (usbSwitching) {
            statusText = "USB 模式切换中...";
            badgeBg = Color.parseColor("#1EFFFFFF");
            badgeText = COLOR_TEXT_PRIMARY;
        } else if (usbDeviceMode) {
            boolean usbConfigured = PortalSystemHelper.isUsbDeviceConfigured();
            statusText = usbConfigured
                    ? "USB 有线ADB已连  •  点此切回手柄"
                    : "USB 有线ADB  •  手柄暂断 · 点此切回";
            badgeBg = Color.parseColor("#24F59E0B");
            badgeText = Color.parseColor("#FCD34D");
        } else if (wifiAdb && effectiveTlsPort > 0 && ip != null) {
            if (localAdbAuthorized) {
                statusText = "无线ADB  " + ip + ":" + effectiveTlsPort + "  •  已就绪";
                badgeBg = Color.parseColor("#1834D399");
                badgeText = COLOR_ACCENT_GREEN;
            } else {
                statusText = "无线ADB  " + ip + ":" + effectiveTlsPort + "  •  点此配对";
                badgeBg = Color.parseColor("#24F59E0B");
                badgeText = Color.parseColor("#FCD34D");
            }
        } else if (effectiveTcpPort > 0 && ip != null) {
            statusText = "ADB  " + ip + ":" + effectiveTcpPort;
            badgeBg = Color.parseColor("#1834D399");
            badgeText = COLOR_ACCENT_GREEN;
        } else if (wifiAdb && ip != null) {
            statusText = "无线ADB已开  " + ip + " · 点此配对";
            badgeBg = Color.parseColor("#24F59E0B");
            badgeText = Color.parseColor("#FCD34D");
        } else if (ip != null) {
            statusText = "Wi-Fi  " + ip + "  •  无线ADB未开 · 点此配对";
            badgeBg = COLOR_PANEL;
            badgeText = COLOR_TEXT_SECONDARY;
        } else {
            statusText = "Wi-Fi 未连接";
            badgeBg = COLOR_PANEL;
            badgeText = COLOR_TEXT_SECONDARY;
            allowTap = false;
        }

        adbStatusPillBgColor = badgeBg;
        adbStatusView.setText(statusText);
        adbStatusView.setTextColor(badgeText);
        adbStatusView.setClickable(allowTap);
        adbStatusView.setFocusable(allowTap);
        adbStatusView.setBackground(adbStatusView.hasFocus() && allowTap
                ? makeGlassRect(COLOR_CARD_FOCUSED, dp(14), true)
                : LiquidGlassDrawable.floatingPill(badgeBg, dp(14)));

        String storage = PortalSystemHelper.getStorageText();
        if (storageStatusView != null) {
            if (!storage.isEmpty()) {
                storageStatusView.setText(storage);
                storageStatusView.setVisibility(View.VISIBLE);
            } else {
                storageStatusView.setVisibility(View.GONE);
            }
        }
        if (headerWifiIcon != null) {
            headerWifiIcon.setConnected(PortalSystemHelper.isWifiConnected(this));
        }
        int batteryPct = PortalSystemHelper.getBatteryPercent(this);
        boolean charging = PortalSystemHelper.isBatteryCharging(this);
        if (headerBatteryText != null) {
            headerBatteryText.setText(batteryPct >= 0 ? (batteryPct + "%") : "--%");
        }
        if (headerBatteryIcon != null) {
            headerBatteryIcon.setBattery(batteryPct, charging);
        }
        if (headerClockView != null) {
            headerClockView.setText(clockFormat.format(new Date()));
        }
    }

    private void populateRunningRow() {
        recentRow.removeAllViews();

        List<PortalSystemHelper.AppEntry> runningUserApps = new ArrayList<>();
        if (localAdbAuthorized) {
            for (PortalSystemHelper.AppEntry entry : allUserApps) {
                if (runningPackages.contains(entry.packageName)) {
                    runningUserApps.add(entry);
                }
            }
            Collections.sort(runningUserApps, new Comparator<PortalSystemHelper.AppEntry>() {
                @Override
                public int compare(PortalSystemHelper.AppEntry a, PortalSystemHelper.AppEntry b) {
                    if (a.lastTimeUsed != b.lastTimeUsed) {
                        return Long.compare(b.lastTimeUsed, a.lastTimeUsed);
                    }
                    return a.label.compareToIgnoreCase(b.label);
                }
            });
            runningSectionTitle.setText("正在运行（" + runningUserApps.size() + " 个）");
        } else {
            runningSectionTitle.setText("正在运行（等待本机无线 ADB 就绪...）");
        }

        if (runningUserApps.isEmpty()) {
            TextView emptyPill = new TextView(this);
            emptyPill.setText(localAdbAuthorized ? "当前没有后台运行的第三方应用" : "开启无线 ADB 后自动显示真实后台运行应用");
            emptyPill.setTextColor(COLOR_TEXT_SECONDARY);
            emptyPill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            emptyPill.setPadding(dp(16), dp(12), dp(16), dp(12));
            emptyPill.setBackground(LiquidGlassDrawable.subtleCard(COLOR_PANEL, dp(14)));
            recentRow.addView(emptyPill);
            return;
        }

        for (final PortalSystemHelper.AppEntry entry : runningUserApps) {
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.HORIZONTAL);
            card.setGravity(Gravity.CENTER_VERTICAL);
            card.setPadding(dp(10), dp(8), dp(12), dp(8));
            card.setBackground(LiquidGlassDrawable.subtleCard(COLOR_PANEL, dp(16)));

            LinearLayout launchArea = new LinearLayout(this);
            launchArea.setOrientation(LinearLayout.HORIZONTAL);
            launchArea.setGravity(Gravity.CENTER_VERTICAL);
            launchArea.setFocusable(true);
            launchArea.setDefaultFocusHighlightEnabled(false);
            launchArea.setClickable(true);
            launchArea.setPadding(dp(8), dp(6), dp(10), dp(6));
            launchArea.setBackground(null);
            launchArea.setOnFocusChangeListener(new View.OnFocusChangeListener() {
                @Override
                public void onFocusChange(View v, boolean hasFocus) {
                    if (hasFocus) {
                        focusedApp = entry;
                        focusedInRunningRow = true;
                    }
                    v.setBackground(hasFocus
                            ? makeGlassRect(COLOR_CARD_FOCUSED, dp(12), true)
                            : null);
                }
            });
            launchArea.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    launchAppEntry(entry);
                }
            });
            launchArea.setOnLongClickListener(new View.OnLongClickListener() {
                @Override
                public boolean onLongClick(View v) {
                    stopSingleApp(entry);
                    return true;
                }
            });

            View icon = createRoundedIconView(entry.icon, dp(38), dp(10));
            launchArea.addView(icon, new LinearLayout.LayoutParams(dp(38), dp(38)));

            LinearLayout textCol = new LinearLayout(this);
            textCol.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams textLp = new LinearLayout.LayoutParams(
                    dp(116), ViewGroup.LayoutParams.WRAP_CONTENT);
            textLp.leftMargin = dp(10);

            TextView name = new TextView(this);
            name.setText(entry.label);
            name.setTextColor(COLOR_TEXT_PRIMARY);
            name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            name.setTypeface(Typeface.DEFAULT_BOLD);
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.END);
            textCol.addView(name);

            TextView sub = new TextView(this);
            String timeText = PortalSystemHelper.formatRelativeTime(entry.lastTimeUsed);
            sub.setText(timeText.isEmpty() ? "● 运行中" : "● 运行中 · " + timeText);
            sub.setTextColor(COLOR_ACCENT_GREEN);
            sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            sub.setSingleLine(true);
            textCol.addView(sub);

            launchArea.addView(textCol, textLp);
            card.addView(launchArea);

            TextView stopBtn = createActionPill("停止", COLOR_ACCENT_RED_BG, COLOR_ACCENT_RED_BG_FOCUSED);
            stopBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            stopBtn.setPadding(dp(12), dp(6), dp(12), dp(6));
            stopBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    stopSingleApp(entry);
                }
            });
            LinearLayout.LayoutParams stopLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            stopLp.leftMargin = dp(6);
            card.addView(stopBtn, stopLp);

            LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            cardLp.rightMargin = dp(12);
            recentRow.addView(card, cardLp);
        }
    }

    private void populateAppGrid() {
        appGridContainer.removeAllViews();
        if (allUserApps.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("未找到第三方应用");
            empty.setTextColor(COLOR_TEXT_SECONDARY);
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            empty.setPadding(dp(8), dp(24), dp(8), dp(24));
            appGridContainer.addView(empty);
            return;
        }

        final int columns = 4;
        int total = allUserApps.size();
        View firstCard = null;

        for (int i = 0; i < total; i += columns) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rowLp.bottomMargin = dp(12);

            for (int c = 0; c < columns; c++) {
                int idx = i + c;
                LinearLayout.LayoutParams cellLp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                if (c < columns - 1) {
                    cellLp.rightMargin = dp(12);
                }
                if (idx < total) {
                    View card = createAppCard(allUserApps.get(idx));
                    if (firstCard == null) {
                        firstCard = card;
                    }
                    row.addView(card, cellLp);
                } else {
                    View filler = new View(this);
                    row.addView(filler, cellLp);
                }
            }
            appGridContainer.addView(row, rowLp);
        }

        if (firstCard != null && getCurrentFocus() == null) {
            firstCard.requestFocus();
        }
    }

    private View createAppCard(final PortalSystemHelper.AppEntry entry) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(dp(14), dp(14), dp(14), dp(14));
        card.setFocusable(true);
        card.setDefaultFocusHighlightEnabled(false);
        card.setClickable(true);
        card.setBackground(LiquidGlassDrawable.subtleCard(COLOR_CARD, dp(16)));

        card.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override
            public void onFocusChange(View v, boolean hasFocus) {
                if (hasFocus) {
                    focusedApp = entry;
                    focusedInRunningRow = false;
                }
                v.setBackground(hasFocus
                        ? makeGlassRect(COLOR_CARD_FOCUSED, dp(16), true)
                        : LiquidGlassDrawable.subtleCard(COLOR_CARD, dp(16)));
            }
        });

        card.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                launchAppEntry(entry);
            }
        });

        card.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                showUninstallModal(entry);
                return true;
            }
        });

        View icon = createRoundedIconView(entry.icon, dp(44), dp(12));
        card.addView(icon, new LinearLayout.LayoutParams(dp(44), dp(44)));

        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams infoLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        infoLp.leftMargin = dp(12);

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView name = new TextView(this);
        name.setText(entry.label);
        name.setTextColor(COLOR_TEXT_PRIMARY);
        name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        titleRow.addView(name, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (localAdbAuthorized && runningPackages.contains(entry.packageName)) {
            TextView runningBadge = new TextView(this);
            runningBadge.setText("● 运行中");
            runningBadge.setTextColor(COLOR_ACCENT_GREEN);
            runningBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            runningBadge.setTypeface(Typeface.DEFAULT_BOLD);
            runningBadge.setSingleLine(true);
            LinearLayout.LayoutParams badgeLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            badgeLp.leftMargin = dp(6);
            titleRow.addView(runningBadge, badgeLp);
        }

        info.addView(titleRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView pkgView = new TextView(this);
        pkgView.setText(entry.packageName);
        pkgView.setTextColor(COLOR_TEXT_TERTIARY);
        pkgView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        pkgView.setSingleLine(true);
        pkgView.setEllipsize(TextUtils.TruncateAt.END);
        pkgView.setPadding(0, dp(2), 0, 0);
        info.addView(pkgView);

        card.addView(info, infoLp);
        return card;
    }

    private void launchAppEntry(PortalSystemHelper.AppEntry entry) {
        if (!PortalSystemHelper.launchApp(this, entry)) {
            showBanner("启动失败：" + entry.label, true);
        }
    }

    private void stopSingleApp(final PortalSystemHelper.AppEntry entry) {
        final int tlsPort = getEffectiveTlsPort();
        if (tlsPort <= 0) {
            showBanner("请先开启无线 ADB 以停止后台应用", true);
            return;
        }
        adbExecutor.execute(new Runnable() {
            @Override
            public void run() {
                final LocalAdbClient.ShellResult res = LocalAdbClient.forceStopPackage(
                        PortalLauncherActivity.this, tlsPort, entry.packageName);
                final Set<String> live = res.ok
                        ? LocalAdbClient.queryRunningPackages(PortalLauncherActivity.this, tlsPort)
                        : null;
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing() || isDestroyed()) {
                            return;
                        }
                        if (res.ok) {
                            localAdbAuthorized = true;
                            if (live != null) {
                                runningPackages = live;
                            } else {
                                runningPackages.remove(entry.packageName);
                            }
                            updateTopStatus();
                            populateRunningRow();
                            populateAppGrid();
                            showBanner("已停止 " + entry.label, false);
                        } else {
                            showBanner("停止失败：" + (res.error != null ? res.error : "本机 ADB 未授权"), true);
                        }
                    }
                });
            }
        });
    }

    private void stopAllApps() {
        final int tlsPort = getEffectiveTlsPort();
        if (tlsPort <= 0) {
            showBanner("本机无线 ADB 尚未配对，请先完成配对", true);
            if (PortalSystemHelper.getWifiIpAddress(this) != null) {
                showPairingModal();
            }
            return;
        }
        if (!localAdbAuthorized && parsePort(PortalSystemHelper.getSystemProperty("service.adb.tcp.port")) <= 0) {
            showBanner("本机无线 ADB 未授权，请先配对", true);
            showPairingModal();
            return;
        }
        final List<String> targets = new ArrayList<>();
        for (PortalSystemHelper.AppEntry entry : allUserApps) {
            if (!localAdbAuthorized || runningPackages.contains(entry.packageName)) {
                targets.add(entry.packageName);
            }
        }
        if (targets.isEmpty()) {
            showBanner("当前没有正在后台运行的第三方应用", false);
            return;
        }
        adbExecutor.execute(new Runnable() {
            @Override
            public void run() {
                final LocalAdbClient.ShellResult res = LocalAdbClient.forceStopPackages(
                        PortalLauncherActivity.this, tlsPort, targets);
                final Set<String> live = res.ok
                        ? LocalAdbClient.queryRunningPackages(PortalLauncherActivity.this, tlsPort)
                        : null;
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing() || isDestroyed()) {
                            return;
                        }
                        if (res.ok) {
                            localAdbAuthorized = true;
                            if (live != null) {
                                runningPackages = live;
                            } else {
                                runningPackages.clear();
                            }
                            updateTopStatus();
                            populateRunningRow();
                            populateAppGrid();
                            showBanner("已关闭 " + targets.size() + " 个后台应用", false);
                        } else {
                            showBanner("清理失败：" + (res.error != null ? res.error : "本机 ADB 未授权"), true);
                        }
                    }
                });
            }
        });
    }

    private void toggleWifiAdb() {
        if (!PortalSystemHelper.hasWriteSecureSettings(this)) {
            showBanner("缺少 WRITE_SECURE_SETTINGS 授权，请用 ADB 执行 pm grant", true);
            return;
        }
        boolean target = !PortalSystemHelper.isWifiAdbEnabled(this);
        PortalPrefs.setAutoWifiAdbEnabled(this, target);
        if (!target) {
            discoveredTlsPort = -1;
            localAdbAuthorized = false;
            runningPackages.clear();
        }
        boolean ok = PortalSystemHelper.setWifiAdbEnabled(this, target);
        if (ok) {
            showBanner(target ? "已开启无线 ADB，正在检测端口..." : "已关闭无线 ADB（且停止开机自启）", false);
            if (target) {
                restartNsdDiscovery();
            }
            mainHandler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    refreshAll(false);
                }
            }, 1800L);
        } else {
            showBanner("切换无线 ADB 失败", true);
        }
        updateTopStatus();
        populateRunningRow();
        populateAppGrid();
    }

    private void cycleScreenTimeout() {
        if (!PortalSystemHelper.hasWriteSettings(this)) {
            showBanner("缺少 WRITE_SETTINGS 授权，请用 ADB 授予 appops WRITE_SETTINGS", true);
            return;
        }
        int current = PortalSystemHelper.getScreenOffTimeoutMs(this);
        int next = PortalSystemHelper.nextTimeoutMs(current);
        if (PortalSystemHelper.setScreenOffTimeoutMs(this, next)) {
            PortalPrefs.setPreferredScreenTimeoutMs(this, next);
            updateTopStatus();
            showBanner("息屏时间已设为 " + PortalSystemHelper.formatTimeout(next) + "（重启后自动恢复）", false);
        } else {
            showBanner("修改息屏时间失败", true);
        }
    }

    private void toggleCaptivePortal() {
        if (!PortalSystemHelper.hasWriteSecureSettings(this)) {
            showBanner("缺少 WRITE_SECURE_SETTINGS 授权，请用 ADB 执行 pm grant", true);
            return;
        }
        boolean targetDomestic = !PortalSystemHelper.isDomesticCaptivePortal(this);
        if (PortalSystemHelper.setDomesticCaptivePortal(this, targetDomestic)) {
            updateTopStatus();
            showBanner(
                    targetDomestic
                            ? "已切换为国内 Wi-Fi 联网校验（重连 Wi-Fi 或重启后生效）"
                            : "已恢复系统默认 Wi-Fi 联网校验",
                    false);
        } else {
            showBanner("修改 Wi-Fi 联网校验失败", true);
        }
    }

    private FrameLayout buildInstallOverlay() {
        FrameLayout scrim = new FrameLayout(this);
        scrim.setBackgroundColor(Color.parseColor("#B806070A"));
        scrim.setClickable(true);
        scrim.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hideInstallModal();
            }
        });
        scrim.setFocusable(false);
        scrim.setFocusableInTouchMode(false);
        scrim.setDefaultFocusHighlightEnabled(false);
        scrim.setVisibility(View.GONE);

        LinearLayout dialog = new LinearLayout(this);
        dialog.setOrientation(LinearLayout.HORIZONTAL);
        dialog.setGravity(Gravity.CENTER_VERTICAL);
        dialog.setPadding(dp(26), dp(24), dp(26), dp(24));
        dialog.setClickable(true);
        dialog.setFocusable(false);
        dialog.setFocusableInTouchMode(false);
        dialog.setDefaultFocusHighlightEnabled(false);
        dialog.setBackground(LiquidGlassDrawable.floatingPill(Color.parseColor("#EE16181D"), dp(22)));

        // Left: Crisp white rounded QR card
        final int qrRadius = dp(14);
        FrameLayout qrFrame = new FrameLayout(this);
        qrFrame.setBackgroundColor(Color.WHITE);
        qrFrame.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), qrRadius);
            }
        });
        qrFrame.setClipToOutline(true);

        installQrView = new ImageView(this);
        installQrView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        qrFrame.addView(installQrView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        LinearLayout.LayoutParams qrLp = new LinearLayout.LayoutParams(dp(188), dp(188));
        qrLp.rightMargin = dp(24);
        dialog.addView(qrFrame, qrLp);

        // Right: Title, URL pill, live status, Close button
        LinearLayout rightCol = new LinearLayout(this);
        rightCol.setOrientation(LinearLayout.VERTICAL);

        TextView title = new TextView(this);
        title.setText("无线安装应用");
        title.setTextColor(COLOR_TEXT_PRIMARY);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        rightCol.addView(title);

        TextView sub = new TextView(this);
        sub.setText("手机或电脑浏览器扫码，或在同局域网访问下方地址上传 APK");
        sub.setTextColor(COLOR_TEXT_SECONDARY);
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        sub.setPadding(0, dp(5), 0, dp(12));
        rightCol.addView(sub);

        installUrlView = new TextView(this);
        installUrlView.setTextColor(COLOR_TEXT_PRIMARY);
        installUrlView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        installUrlView.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        installUrlView.setPadding(dp(14), dp(9), dp(14), dp(9));
        installUrlView.setBackground(LiquidGlassDrawable.subtleCard(Color.parseColor("#18FFFFFF"), dp(12)));
        rightCol.addView(installUrlView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        installStatusView = new TextView(this);
        installStatusView.setTextColor(COLOR_TEXT_SECONDARY);
        installStatusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        installStatusView.setPadding(dp(2), dp(12), dp(2), dp(16));
        installStatusView.setMinLines(2);
        rightCol.addView(installStatusView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setGravity(Gravity.END);

        installCloseBtn = createActionPill("关闭", COLOR_CARD, COLOR_CARD_FOCUSED);
        installCloseBtn.setPadding(dp(24), dp(9), dp(24), dp(9));
        installCloseBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hideInstallModal();
            }
        });
        btnRow.addView(installCloseBtn);
        rightCol.addView(btnRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        dialog.addView(rightCol, new LinearLayout.LayoutParams(
                dp(360), ViewGroup.LayoutParams.WRAP_CONTENT));

        scrim.addView(dialog, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        return scrim;
    }

    private boolean isInstallModalVisible() {
        return installOverlay != null && installOverlay.getVisibility() == View.VISIBLE;
    }

    private void showInstallModal() {
        String ip = PortalSystemHelper.getWifiIpAddress(this);
        if (ip == null || ip.isEmpty()) {
            showBanner("请先连接 Wi-Fi 再使用无线安装", true);
            return;
        }
        if (getEffectiveTlsPort() <= 0 || (!localAdbAuthorized
                && parsePort(PortalSystemHelper.getSystemProperty("service.adb.tcp.port")) <= 0)) {
            showBanner("本机无线 ADB 尚未配对，请先完成无线调试配对", true);
            showPairingModal();
            return;
        }

        stopApkWebServer();
        apkWebServer = new PortalApkWebServer(
                this,
                new PortalApkWebServer.TlsPortProvider() {
                    @Override
                    public int getEffectiveTlsPort() {
                        return PortalLauncherActivity.this.getEffectiveTlsPort();
                    }
                },
                new PortalApkWebServer.Callback() {
                    @Override
                    public void onStatusChanged(final String statusText, final boolean isError, final boolean isSuccess) {
                        mainHandler.post(new Runnable() {
                            @Override
                            public void run() {
                                if (installStatusView == null) {
                                    return;
                                }
                                installStatusView.setText(statusText);
                                if (isError) {
                                    installStatusView.setTextColor(COLOR_ACCENT_RED);
                                } else if (isSuccess) {
                                    installStatusView.setTextColor(COLOR_ACCENT_GREEN);
                                } else {
                                    installStatusView.setTextColor(COLOR_TEXT_PRIMARY);
                                }
                            }
                        });
                    }

                    @Override
                    public void onAppInstalled(final String fileName) {
                        mainHandler.post(new Runnable() {
                            @Override
                            public void run() {
                                if (!isFinishing() && !isDestroyed()) {
                                    refreshAll(false);
                                    showBanner("已安装 " + fileName, false);
                                }
                            }
                        });
                    }
                });

        int port;
        try {
            port = apkWebServer.start();
        } catch (Exception e) {
            stopApkWebServer();
            showBanner("启动局域网服务失败：" + e.getMessage(), true);
            return;
        }

        String url = "http://" + ip + ":" + port;
        installUrlView.setText(url);
        Bitmap qr = QrCodeGenerator.createBitmap(url, dp(188));
        installQrView.setImageBitmap(qr);
        installStatusView.setText("等待上传 APK...（上传后自动静默安装并清理临时文件）");
        installStatusView.setTextColor(COLOR_TEXT_SECONDARY);

        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        installOverlay.setVisibility(View.VISIBLE);
        installCloseBtn.post(new Runnable() {
            @Override
            public void run() {
                installCloseBtn.requestFocus();
            }
        });
    }

    private void hideInstallModal() {
        stopApkWebServer();
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (installOverlay != null) {
            installOverlay.setVisibility(View.GONE);
        }
    }

    private void stopApkWebServer() {
        if (apkWebServer != null) {
            apkWebServer.stop();
            apkWebServer = null;
        }
    }

    private void handleOpenWifiExtra(Intent intent) {
        if (intent != null && intent.getBooleanExtra(EXTRA_OPEN_WIFI_MODAL, false)) {
            intent.removeExtra(EXTRA_OPEN_WIFI_MODAL);
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    if (!isFinishing() && !isDestroyed()) {
                        showWifiModal();
                    }
                }
            });
            return;
        }
        if (intent != null && intent.getBooleanExtra(EXTRA_OPEN_TOUCHPAD_MODAL, false)) {
            intent.removeExtra(EXTRA_OPEN_TOUCHPAD_MODAL);
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    if (!isFinishing() && !isDestroyed()) {
                        showTouchpadModal();
                    }
                }
            });
        }
    }

    private FrameLayout buildWifiOverlay() {
        FrameLayout scrim = new FrameLayout(this);
        scrim.setBackgroundColor(Color.parseColor("#B806070A"));
        scrim.setVisibility(View.GONE);
        scrim.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (isWifiPasswordPanelVisible()) {
                    showWifiListPanel(true);
                } else {
                    hideWifiModal();
                }
            }
        });
        scrim.setFocusable(false);
        scrim.setFocusableInTouchMode(false);
        scrim.setDefaultFocusHighlightEnabled(false);

        LinearLayout dialog = new LinearLayout(this);
        wifiDialogCard = dialog;
        dialog.setOrientation(LinearLayout.VERTICAL);
        dialog.setPadding(dp(26), dp(22), dp(26), dp(20));
        dialog.setBackground(LiquidGlassDrawable.floatingPill(Color.parseColor("#EE16181D"), dp(20)));
        dialog.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                // Consume clicks inside dialog so scrim does not dismiss it.
            }
        });
        dialog.setFocusable(false);
        dialog.setFocusableInTouchMode(false);
        dialog.setDefaultFocusHighlightEnabled(false);

        // --- Sub-view A: Wi-Fi list panel ---
        wifiListPanel = new LinearLayout(this);
        wifiListPanel.setOrientation(LinearLayout.VERTICAL);

        LinearLayout headerRow = new LinearLayout(this);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);

        TextView title = new TextView(this);
        title.setText("Wi-Fi 网络");
        title.setTextColor(COLOR_TEXT_PRIMARY);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        titleCol.addView(title);

        wifiSummaryView = new TextView(this);
        wifiSummaryView.setTextColor(COLOR_TEXT_SECONDARY);
        wifiSummaryView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        wifiSummaryView.setPadding(0, dp(3), 0, 0);
        titleCol.addView(wifiSummaryView);

        headerRow.addView(titleCol, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        wifiScanBtn = createActionPill("扫描", COLOR_CARD, COLOR_CARD_FOCUSED);
        wifiScanBtn.setPadding(dp(18), dp(8), dp(18), dp(8));
        wifiScanBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                refreshWifiListAsync(true);
            }
        });
        headerRow.addView(wifiScanBtn, pillMargins());

        wifiCloseBtn = createActionPill("关闭", COLOR_CARD, COLOR_CARD_FOCUSED);
        wifiCloseBtn.setPadding(dp(18), dp(8), dp(18), dp(8));
        wifiCloseBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hideWifiModal();
            }
        });
        headerRow.addView(wifiCloseBtn);

        wifiListPanel.addView(headerRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        wifiStatusView = new TextView(this);
        wifiStatusView.setTextColor(COLOR_TEXT_SECONDARY);
        wifiStatusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        wifiStatusView.setPadding(dp(2), dp(10), dp(2), dp(10));
        wifiListPanel.addView(wifiStatusView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        ScrollView listScroll = new ScrollView(this);
        listScroll.setVerticalScrollBarEnabled(false);
        listScroll.setVerticalFadingEdgeEnabled(true);
        listScroll.setFadingEdgeLength(dp(12));
        listScroll.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        listScroll.setFocusable(false);
        listScroll.setDefaultFocusHighlightEnabled(false);

        wifiListContainer = new LinearLayout(this);
        wifiListContainer.setOrientation(LinearLayout.VERTICAL);
        wifiListContainer.setPadding(dp(2), dp(2), dp(2), dp(6));
        listScroll.addView(wifiListContainer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        wifiListPanel.addView(listScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(312)));

        dialog.addView(wifiListPanel, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // --- Sub-view B: Password entry panel (inline inside same modal, no AlertDialog) ---
        wifiPasswordPanel = new LinearLayout(this);
        wifiPasswordPanel.setOrientation(LinearLayout.VERTICAL);
        wifiPasswordPanel.setVisibility(View.GONE);

        wifiPwdTitleView = new TextView(this);
        wifiPwdTitleView.setTextColor(COLOR_TEXT_PRIMARY);
        wifiPwdTitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19);
        wifiPwdTitleView.setTypeface(Typeface.DEFAULT_BOLD);
        wifiPasswordPanel.addView(wifiPwdTitleView);

        wifiPwdSubView = new TextView(this);
        wifiPwdSubView.setTextColor(COLOR_TEXT_SECONDARY);
        wifiPwdSubView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        wifiPwdSubView.setPadding(0, dp(4), 0, dp(16));
        wifiPasswordPanel.addView(wifiPwdSubView);

        LinearLayout pwdRow = new LinearLayout(this);
        pwdRow.setOrientation(LinearLayout.HORIZONTAL);
        pwdRow.setGravity(Gravity.CENTER_VERTICAL);

        wifiPwdInput = new EditText(this);
        wifiPwdInput.setHint("输入 Wi-Fi 密码（8–63 位）");
        wifiPwdInput.setHintTextColor(COLOR_TEXT_TERTIARY);
        wifiPwdInput.setTextColor(COLOR_TEXT_PRIMARY);
        wifiPwdInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        wifiPwdInput.setSingleLine(true);
        wifiPwdInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        wifiPwdInput.setImeOptions(EditorInfo.IME_ACTION_DONE);
        wifiPwdInput.setPadding(dp(14), dp(11), dp(14), dp(11));
        wifiPwdInput.setDefaultFocusHighlightEnabled(false);
        wifiPwdInput.setBackground(LiquidGlassDrawable.subtleCard(Color.parseColor("#1AFFFFFF"), dp(12)));
        wifiPwdInput.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override
            public void onFocusChange(View v, boolean hasFocus) {
                v.setBackground(hasFocus
                        ? makeGlassRect(Color.parseColor("#24FFFFFF"), dp(12), true)
                        : LiquidGlassDrawable.subtleCard(Color.parseColor("#1AFFFFFF"), dp(12)));
            }
        });
        wifiPwdInput.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int actionId, KeyEvent event) {
                if (actionId == EditorInfo.IME_ACTION_DONE
                        || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                        && event.getAction() == KeyEvent.ACTION_DOWN)) {
                    submitWifiPassword();
                    return true;
                }
                return false;
            }
        });
        LinearLayout.LayoutParams pwdInputLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        pwdInputLp.rightMargin = dp(10);
        pwdRow.addView(wifiPwdInput, pwdInputLp);

        wifiPwdToggleBtn = createActionPill("显示密码", COLOR_CARD, COLOR_CARD_FOCUSED);
        wifiPwdToggleBtn.setPadding(dp(16), dp(11), dp(16), dp(11));
        wifiPwdToggleBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleWifiPasswordVisibility();
            }
        });
        pwdRow.addView(wifiPwdToggleBtn);

        wifiPasswordPanel.addView(pwdRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout pwdBtnRow = new LinearLayout(this);
        pwdBtnRow.setOrientation(LinearLayout.HORIZONTAL);
        pwdBtnRow.setGravity(Gravity.END);
        pwdBtnRow.setPadding(0, dp(22), 0, 0);

        wifiPwdBackBtn = createActionPill("返回列表", COLOR_CARD, COLOR_CARD_FOCUSED);
        wifiPwdBackBtn.setPadding(dp(22), dp(10), dp(22), dp(10));
        wifiPwdBackBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showWifiListPanel(true);
            }
        });
        pwdBtnRow.addView(wifiPwdBackBtn, pillMargins());

        wifiPwdConnectBtn = createActionPill("连接", Color.parseColor("#2434D399"), Color.parseColor("#4D34D399"));
        wifiPwdConnectBtn.setPadding(dp(26), dp(10), dp(26), dp(10));
        wifiPwdConnectBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                submitWifiPassword();
            }
        });
        pwdBtnRow.addView(wifiPwdConnectBtn);

        wifiPasswordPanel.addView(pwdBtnRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        dialog.addView(wifiPasswordPanel, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        scrim.addView(dialog, new FrameLayout.LayoutParams(
                dp(660), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        return scrim;
    }

    private boolean isWifiModalVisible() {
        return wifiOverlay != null && wifiOverlay.getVisibility() == View.VISIBLE;
    }

    private boolean isWifiPasswordPanelVisible() {
        return wifiPasswordPanel != null && wifiPasswordPanel.getVisibility() == View.VISIBLE;
    }

    private void showWifiModal() {
        if (isInstallModalVisible()) {
            hideInstallModal();
        }
        if (isUninstallModalVisible()) {
            hideUninstallModal();
        }
        if (isEmbeddedQuickMenuVisible()) {
            embeddedQuickMenu.dismissImmediate();
        }
        showWifiListPanel(false);
        wifiPendingAutoScan = true;
        wifiOverlay.setVisibility(View.VISIBLE);
        wifiSummaryView.setText("正在读取当前 Wi-Fi 状态...");
        wifiStatusView.setText("正在读取已保存与附近网络...");
        wifiStatusView.setTextColor(COLOR_TEXT_SECONDARY);
        requestDefaultWifiFocus();
        refreshWifiListAsync(false);
    }

    private void hideWifiModal() {
        mainHandler.removeCallbacks(wifiPollConnectRunnable);
        wifiPollRemaining = 0;
        wifiPendingAutoScan = false;
        wifiConnectingTargetSsid = null;
        pendingWifiEntry = null;
        hideSoftKeyboard();
        if (wifiOverlay != null) {
            wifiOverlay.setVisibility(View.GONE);
        }
    }

    private void showWifiListPanel(boolean focusScan) {
        hideSoftKeyboard();
        pendingWifiEntry = null;
        if (wifiPasswordPanel != null) {
            wifiPasswordPanel.setVisibility(View.GONE);
        }
        if (wifiListPanel != null) {
            wifiListPanel.setVisibility(View.VISIBLE);
        }
        if (wifiDialogCard != null) {
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) wifiDialogCard.getLayoutParams();
            if (lp != null) {
                lp.gravity = Gravity.CENTER;
                lp.topMargin = 0;
                wifiDialogCard.setLayoutParams(lp);
            }
        }
        if (focusScan) {
            requestDefaultWifiFocus();
        }
    }

    private void showWifiPasswordPanel(PortalWifiCli.WifiEntry entry) {
        pendingWifiEntry = entry;
        wifiPasswordVisible = false;
        wifiPwdTitleView.setText("连接到 " + entry.ssid);
        String band = entry.bandLabel();
        wifiPwdSubView.setText("加密方式：" + entry.securityLabel() + (band.isEmpty() ? "" : ("  •  " + band + " 频段")));
        wifiPwdInput.setText("");
        wifiPwdInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        wifiPwdToggleBtn.setText("显示密码");
        wifiListPanel.setVisibility(View.GONE);
        wifiPasswordPanel.setVisibility(View.VISIBLE);
        if (wifiDialogCard != null) {
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) wifiDialogCard.getLayoutParams();
            if (lp != null) {
                // Anchor near the top so both input and action buttons stay completely above Sony's IME keyboard.
                lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
                lp.topMargin = dp(44);
                wifiDialogCard.setLayoutParams(lp);
            }
        }
        wifiPwdInput.post(new Runnable() {
            @Override
            public void run() {
                if (wifiPwdInput != null && isWifiPasswordPanelVisible()) {
                    wifiPwdInput.requestFocus();
                    InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
                    if (imm != null) {
                        imm.showSoftInput(wifiPwdInput, InputMethodManager.SHOW_IMPLICIT);
                    }
                }
            }
        });
    }

    private void toggleWifiPasswordVisibility() {
        wifiPasswordVisible = !wifiPasswordVisible;
        int sel = wifiPwdInput.getSelectionEnd();
        wifiPwdInput.setInputType(wifiPasswordVisible
                ? (InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)
                : (InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD));
        wifiPwdInput.setSelection(Math.max(0, sel));
        wifiPwdToggleBtn.setText(wifiPasswordVisible ? "隐藏密码" : "显示密码");
    }

    private void hideSoftKeyboard() {
        if (wifiPwdInput == null) {
            return;
        }
        InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.hideSoftInputFromWindow(wifiPwdInput.getWindowToken(), 0);
        }
    }

    private void requestDefaultWifiFocus() {
        final View target = isWifiPasswordPanelVisible() ? wifiPwdInput : wifiScanBtn;
        if (target != null) {
            target.post(new Runnable() {
                @Override
                public void run() {
                    if (isWifiModalVisible()) {
                        target.requestFocus();
                    }
                }
            });
        }
    }

    private void setWifiStatus(String text, boolean isError, boolean isSuccess) {
        if (wifiStatusView == null) {
            return;
        }
        wifiStatusView.setText(text);
        if (isError) {
            wifiStatusView.setTextColor(COLOR_ACCENT_RED);
        } else if (isSuccess) {
            wifiStatusView.setTextColor(COLOR_ACCENT_GREEN);
        } else {
            wifiStatusView.setTextColor(COLOR_TEXT_SECONDARY);
        }
    }

    private void refreshWifiListAsync(final boolean triggerScan) {
        if (wifiScanning) {
            return;
        }
        wifiScanning = true;
        if (wifiScanBtn != null) {
            wifiScanBtn.setText(triggerScan ? "扫描中..." : "读取中...");
        }
        if (wifiConnectingTargetSsid == null) {
            setWifiStatus(triggerScan ? "正在扫描附近 Wi-Fi（约 5 秒）..." : "正在读取 Wi-Fi 列表...", false, false);
        }
        final int tlsPort = getEffectiveTlsPort();
        wifiExecutor.execute(new Runnable() {
            @Override
            public void run() {
                final PortalWifiCli.WifiSnapshot snap = PortalWifiCli.queryWifi(
                        PortalLauncherActivity.this, tlsPort, triggerScan);
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        wifiScanning = false;
                        if (isFinishing() || isDestroyed()) {
                            return;
                        }
                        if (wifiScanBtn != null) {
                            wifiScanBtn.setText("扫描");
                        }
                        renderWifiSnapshot(snap, triggerScan);
                    }
                });
            }
        });
    }

    private void renderWifiSnapshot(PortalWifiCli.WifiSnapshot snap, boolean fromScan) {
        if (!isWifiModalVisible()) {
            return;
        }
        if (!snap.ok) {
            wifiSummaryView.setText("无法读取 Wi-Fi 状态");
            setWifiStatus("读取失败：" + snap.error + "（需已通过引导授权本机无线 ADB）", true, false);
            return;
        }

        if (!snap.wifiEnabled) {
            wifiSummaryView.setText("Wi-Fi 已关闭");
        } else if (!snap.connectedSsid.isEmpty()) {
            StringBuilder sum = new StringBuilder();
            sum.append("当前已连接：").append(snap.connectedSsid);
            if (snap.connectedFreq >= 4900) {
                sum.append("  •  5G");
            } else if (snap.connectedFreq >= 2400) {
                sum.append("  •  2.4G");
            }
            if (!snap.connectedIp.isEmpty()) {
                sum.append("  •  ").append(snap.connectedIp);
            }
            wifiSummaryView.setText(sum.toString());
        } else {
            wifiSummaryView.setText("当前未连接 Wi-Fi（可点击下方网络直接连接）");
        }

        if (wifiConnectingTargetSsid == null) {
            int count = snap.entries.size();
            setWifiStatus(
                    fromScan ? ("扫描完成，共发现 " + count + " 个网络 • 点击连接")
                            : ("共 " + count + " 个可用/已保存网络 • 点右上角「扫描」刷新附近信号"),
                    false,
                    false);
        }

        wifiListContainer.removeAllViews();
        if (snap.entries.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("暂未发现 Wi-Fi 网络，请点击「扫描」重试");
            empty.setTextColor(COLOR_TEXT_SECONDARY);
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            empty.setPadding(dp(16), dp(22), dp(16), dp(22));
            empty.setGravity(Gravity.CENTER);
            wifiListContainer.addView(empty, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            return;
        }

        for (final PortalWifiCli.WifiEntry entry : snap.entries) {
            wifiListContainer.addView(createWifiRowView(entry), wifiRowMargins());
        }

        if (!fromScan && wifiPendingAutoScan && snap.wifiEnabled && wifiConnectingTargetSsid == null) {
            wifiPendingAutoScan = false;
            refreshWifiListAsync(true);
        } else if (fromScan) {
            wifiPendingAutoScan = false;
        }
    }

    private View createWifiRowView(final PortalWifiCli.WifiEntry entry) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(10), dp(7), dp(10), dp(7));
        int bgTint = entry.connected ? Color.parseColor("#1834D399") : COLOR_PANEL;
        row.setBackground(LiquidGlassDrawable.subtleCard(bgTint, dp(14)));

        LinearLayout mainArea = new LinearLayout(this);
        mainArea.setOrientation(LinearLayout.HORIZONTAL);
        mainArea.setGravity(Gravity.CENTER_VERTICAL);
        mainArea.setPadding(dp(8), dp(6), dp(10), dp(6));
        mainArea.setFocusable(true);
        mainArea.setClickable(true);
        mainArea.setDefaultFocusHighlightEnabled(false);
        mainArea.setBackground(null);
        mainArea.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override
            public void onFocusChange(View v, boolean hasFocus) {
                v.setBackground(hasFocus ? makeGlassRect(COLOR_CARD_FOCUSED, dp(11), true) : null);
            }
        });
        mainArea.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onWifiEntryClicked(entry);
            }
        });

        PortalQuickMenuOverlay.WifiIconView icon = new PortalQuickMenuOverlay.WifiIconView(this);
        icon.setConnected(entry.connected || entry.inRange);
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(20), dp(16));
        iconLp.rightMargin = dp(12);
        mainArea.addView(icon, iconLp);

        LinearLayout textCol = new LinearLayout(this);
        textCol.setOrientation(LinearLayout.VERTICAL);

        TextView ssidView = new TextView(this);
        ssidView.setText(entry.ssid);
        ssidView.setTextColor(COLOR_TEXT_PRIMARY);
        ssidView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        ssidView.setTypeface(Typeface.DEFAULT_BOLD);
        ssidView.setSingleLine(true);
        ssidView.setEllipsize(TextUtils.TruncateAt.END);
        textCol.addView(ssidView);

        StringBuilder meta = new StringBuilder();
        if (entry.connected) {
            meta.append("● 已连接");
        } else if (entry.saved) {
            meta.append(entry.inRange ? "已保存 • 点击一键连接" : "已保存（不在范围内）");
        } else if (entry.isEnterprise()) {
            meta.append("企业级网络（暂不支持）");
        } else {
            meta.append(entry.needsPassword() ? "需要密码" : "开放网络");
        }
        String band = entry.bandLabel();
        if (!band.isEmpty()) {
            meta.append("  •  ").append(band);
        }
        if (entry.inRange && entry.rssi > -100) {
            meta.append("  •  ").append(entry.rssi).append(" dBm");
        }
        meta.append("  •  ").append(entry.securityLabel());

        TextView metaView = new TextView(this);
        metaView.setText(meta.toString());
        metaView.setTextColor(entry.connected ? COLOR_ACCENT_GREEN : COLOR_TEXT_SECONDARY);
        metaView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        metaView.setSingleLine(true);
        metaView.setEllipsize(TextUtils.TruncateAt.END);
        metaView.setPadding(0, dp(2), 0, 0);
        textCol.addView(metaView);

        mainArea.addView(textCol, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (entry.needsPassword() && !entry.connected) {
            PortalQuickMenuOverlay.PsIconView lockIcon = new PortalQuickMenuOverlay.PsIconView(
                    this, PortalQuickMenuOverlay.PsIconView.ICON_LOCK);
            LinearLayout.LayoutParams lockLp = new LinearLayout.LayoutParams(dp(15), dp(15));
            lockLp.leftMargin = dp(8);
            mainArea.addView(lockIcon, lockLp);
        }

        row.addView(mainArea, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (entry.saved && entry.networkId >= 0) {
            TextView forgetBtn = new TextView(this);
            forgetBtn.setText("忘记");
            forgetBtn.setTextColor(COLOR_TEXT_PRIMARY);
            forgetBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            forgetBtn.setTypeface(Typeface.DEFAULT_BOLD);
            forgetBtn.setPadding(dp(12), dp(7), dp(12), dp(7));
            forgetBtn.setFocusable(true);
            forgetBtn.setClickable(true);
            forgetBtn.setDefaultFocusHighlightEnabled(false);
            forgetBtn.setBackground(LiquidGlassDrawable.quietTile(COLOR_ACCENT_RED_BG, dp(10)));
            forgetBtn.setOnFocusChangeListener(new View.OnFocusChangeListener() {
                @Override
                public void onFocusChange(View v, boolean hasFocus) {
                    v.setBackground(hasFocus
                            ? makeGlassRect(COLOR_ACCENT_RED_BG_FOCUSED, COLOR_ACCENT_RED, dp(10), true)
                            : LiquidGlassDrawable.quietTile(COLOR_ACCENT_RED_BG, dp(10)));
                }
            });
            forgetBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    forgetWifiEntry(entry);
                }
            });
            LinearLayout.LayoutParams fLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            fLp.leftMargin = dp(8);
            row.addView(forgetBtn, fLp);
        }
        return row;
    }

    private LinearLayout.LayoutParams wifiRowMargins() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(7);
        return lp;
    }

    private void onWifiEntryClicked(PortalWifiCli.WifiEntry entry) {
        if (entry.connected) {
            setWifiStatus("已连接到 " + entry.ssid, false, true);
            return;
        }
        if (entry.isEnterprise()) {
            setWifiStatus("暂不支持企业级 802.1X Wi-Fi 认证", true, false);
            return;
        }
        if (entry.saved && entry.networkId >= 0) {
            if (!wifiActionPending) {
                connectSavedWifiEntry(entry);
            }
        } else if (!entry.needsPassword()) {
            if (!wifiActionPending) {
                connectNewWifiEntry(entry, "");
            }
        } else {
            showWifiPasswordPanel(entry);
        }
    }

    private void submitWifiPassword() {
        PortalWifiCli.WifiEntry entry = pendingWifiEntry;
        if (entry == null) {
            showWifiListPanel(true);
            return;
        }
        String password = wifiPwdInput.getText() != null ? wifiPwdInput.getText().toString() : "";
        if (entry.security != PortalWifiCli.SEC_WEP && (password.length() < 8 || password.length() > 63)) {
            showBanner("Wi-Fi 密码长度需为 8–63 位", true);
            return;
        }
        showWifiListPanel(true);
        if (!wifiActionPending) {
            connectNewWifiEntry(entry, password);
        }
    }

    private void connectSavedWifiEntry(final PortalWifiCli.WifiEntry entry) {
        wifiActionPending = true;
        wifiPendingAutoScan = false;
        wifiConnectingTargetSsid = entry.ssid;
        setWifiStatus("正在切换到 " + entry.ssid + "...", false, false);
        final int tlsPort = getEffectiveTlsPort();
        wifiExecutor.execute(new Runnable() {
            @Override
            public void run() {
                final PortalWifiCli.ActionResult res = PortalWifiCli.connectSaved(
                        PortalLauncherActivity.this, tlsPort, entry.networkId);
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        wifiActionPending = false;
                        if (isFinishing() || isDestroyed()) {
                            return;
                        }
                        if (res.ok) {
                            startWifiConnectPolling(entry.ssid);
                        } else {
                            wifiConnectingTargetSsid = null;
                            setWifiStatus("连接失败：" + res.message, true, false);
                        }
                    }
                });
            }
        });
    }

    private void connectNewWifiEntry(final PortalWifiCli.WifiEntry entry, final String password) {
        wifiActionPending = true;
        wifiPendingAutoScan = false;
        wifiConnectingTargetSsid = entry.ssid;
        setWifiStatus("正在保存并连接 " + entry.ssid + "...", false, false);
        final int tlsPort = getEffectiveTlsPort();
        wifiExecutor.execute(new Runnable() {
            @Override
            public void run() {
                final PortalWifiCli.ActionResult res = PortalWifiCli.connectNew(
                        PortalLauncherActivity.this, tlsPort, entry.ssid, entry.security, password);
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        wifiActionPending = false;
                        if (isFinishing() || isDestroyed()) {
                            return;
                        }
                        if (res.ok) {
                            startWifiConnectPolling(entry.ssid);
                        } else {
                            wifiConnectingTargetSsid = null;
                            setWifiStatus("连接失败：" + res.message, true, false);
                        }
                    }
                });
            }
        });
    }

    private void forgetWifiEntry(final PortalWifiCli.WifiEntry entry) {
        if (wifiActionPending || entry.networkId < 0) {
            return;
        }
        wifiActionPending = true;
        setWifiStatus("正在忘记 " + entry.ssid + "...", false, false);
        final int tlsPort = getEffectiveTlsPort();
        wifiExecutor.execute(new Runnable() {
            @Override
            public void run() {
                final PortalWifiCli.ActionResult res = PortalWifiCli.forgetNetwork(
                        PortalLauncherActivity.this, tlsPort, entry.networkId);
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        wifiActionPending = false;
                        if (isFinishing() || isDestroyed()) {
                            return;
                        }
                        if (res.ok) {
                            showBanner("已忘记 " + entry.ssid, false);
                            refreshWifiListAsync(false);
                        } else {
                            setWifiStatus("忘记网络失败：" + res.message, true, false);
                        }
                    }
                });
            }
        });
    }

    private void startWifiConnectPolling(String targetSsid) {
        wifiConnectingTargetSsid = targetSsid;
        wifiPollRemaining = 7;
        setWifiStatus("正在连接 " + targetSsid + "，等待获取 IP...", false, false);
        mainHandler.removeCallbacks(wifiPollConnectRunnable);
        mainHandler.postDelayed(wifiPollConnectRunnable, 1500L);
    }

    private void pollWifiConnectProgress() {
        if (!isWifiModalVisible() || wifiConnectingTargetSsid == null) {
            return;
        }
        final String target = wifiConnectingTargetSsid;
        final int tlsPort = getEffectiveTlsPort();
        wifiExecutor.execute(new Runnable() {
            @Override
            public void run() {
                final PortalWifiCli.WifiSnapshot snap = PortalWifiCli.queryWifi(
                        PortalLauncherActivity.this, tlsPort, false);
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing() || isDestroyed() || !isWifiModalVisible()) {
                            return;
                        }
                        if (snap.ok && target.equals(snap.connectedSsid) && !snap.connectedIp.isEmpty()) {
                            wifiConnectingTargetSsid = null;
                            wifiPollRemaining = 0;
                            renderWifiSnapshot(snap, false);
                            setWifiStatus("已连接到 " + target + "（" + snap.connectedIp + "）", false, true);
                            showBanner("Wi-Fi 已切换至 " + target, false);
                            PortalSystemHelper.restoreBootState(PortalLauncherActivity.this, "wifi_switched");
                            restartNsdDiscovery();
                            updateTopStatus();
                            return;
                        }
                        wifiPollRemaining--;
                        if (wifiPollRemaining > 0) {
                            if (snap.ok) {
                                renderWifiSnapshot(snap, false);
                            }
                            setWifiStatus("正在连接 " + target + "...", false, false);
                            mainHandler.postDelayed(wifiPollConnectRunnable, 1500L);
                        } else {
                            wifiConnectingTargetSsid = null;
                            if (snap.ok) {
                                renderWifiSnapshot(snap, false);
                            }
                            setWifiStatus("连接 " + target + " 超时，请核对密码或信号后重试", true, false);
                        }
                    }
                });
            }
        });
    }

    private static boolean isViewDescendant(View child, ViewGroup ancestor) {
        if (child == null || ancestor == null) {
            return false;
        }
        ViewParent p = child.getParent();
        while (p != null) {
            if (p == ancestor) {
                return true;
            }
            p = p.getParent();
        }
        return false;
    }

    private FrameLayout buildUninstallOverlay() {
        FrameLayout scrim = new FrameLayout(this);
        scrim.setBackgroundColor(Color.parseColor("#B8050912"));
        scrim.setClickable(true);
        scrim.setFocusable(false);
        scrim.setVisibility(View.GONE);
        scrim.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hideUninstallModal();
            }
        });

        LinearLayout dialog = new LinearLayout(this);
        dialog.setOrientation(LinearLayout.VERTICAL);
        dialog.setPadding(dp(24), dp(22), dp(24), dp(20));
        dialog.setClickable(true);
        dialog.setBackground(LiquidGlassDrawable.floatingPill(Color.parseColor("#EB181A1F"), dp(20)));

        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        uninstallIconSlot = new FrameLayout(this);
        topRow.addView(uninstallIconSlot, new LinearLayout.LayoutParams(dp(48), dp(48)));

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams titleColLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        titleColLp.leftMargin = dp(14);

        uninstallTitleView = new TextView(this);
        uninstallTitleView.setTextColor(COLOR_TEXT_PRIMARY);
        uninstallTitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        uninstallTitleView.setTypeface(Typeface.DEFAULT_BOLD);
        titleCol.addView(uninstallTitleView);

        uninstallSubView = new TextView(this);
        uninstallSubView.setTextColor(COLOR_TEXT_SECONDARY);
        uninstallSubView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        uninstallSubView.setPadding(0, dp(3), 0, 0);
        titleCol.addView(uninstallSubView);

        topRow.addView(titleCol, titleColLp);
        dialog.addView(topRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView desc = new TextView(this);
        desc.setText("卸载后将删除该应用及其本地数据，确认继续吗？");
        desc.setTextColor(COLOR_TEXT_SECONDARY);
        desc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        desc.setPadding(0, dp(16), 0, dp(20));
        dialog.addView(desc);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setGravity(Gravity.END);

        uninstallCancelBtn = createActionPill("取消", COLOR_CARD, COLOR_CARD_FOCUSED);
        uninstallCancelBtn.setPadding(dp(22), dp(10), dp(22), dp(10));
        uninstallCancelBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hideUninstallModal();
            }
        });
        btnRow.addView(uninstallCancelBtn, pillMargins());

        uninstallConfirmBtn = createActionPill("确认卸载", COLOR_ACCENT_RED_BG, COLOR_ACCENT_RED_BG_FOCUSED);
        uninstallConfirmBtn.setPadding(dp(22), dp(10), dp(22), dp(10));
        uninstallConfirmBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmUninstallApp();
            }
        });
        btnRow.addView(uninstallConfirmBtn);

        dialog.addView(btnRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        FrameLayout.LayoutParams dlgLp = new FrameLayout.LayoutParams(
                dp(420), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        scrim.addView(dialog, dlgLp);
        return scrim;
    }

    private boolean isUninstallModalVisible() {
        return uninstallOverlay != null && uninstallOverlay.getVisibility() == View.VISIBLE;
    }

    private void showUninstallModal(PortalSystemHelper.AppEntry entry) {
        if (entry == null) {
            return;
        }
        pendingUninstallApp = entry;
        uninstallIconSlot.removeAllViews();
        uninstallIconSlot.addView(
                createRoundedIconView(entry.icon, dp(48), dp(12)),
                new FrameLayout.LayoutParams(dp(48), dp(48)));
        uninstallTitleView.setText("卸载 " + entry.label + "？");
        uninstallSubView.setText(entry.packageName);
        uninstallConfirmBtn.setEnabled(true);
        uninstallConfirmBtn.setText("确认卸载");
        uninstallOverlay.setVisibility(View.VISIBLE);
        uninstallCancelBtn.post(new Runnable() {
            @Override
            public void run() {
                uninstallCancelBtn.requestFocus();
            }
        });
    }

    private void hideUninstallModal() {
        pendingUninstallApp = null;
        if (uninstallOverlay != null) {
            uninstallOverlay.setVisibility(View.GONE);
        }
    }

    private void confirmUninstallApp() {
        final PortalSystemHelper.AppEntry target = pendingUninstallApp;
        if (target == null) {
            hideUninstallModal();
            return;
        }
        final int tlsPort = getEffectiveTlsPort();
        if (tlsPort <= 0) {
            hideUninstallModal();
            showBanner("请先开启无线 ADB 以卸载应用", true);
            return;
        }
        uninstallConfirmBtn.setEnabled(false);
        uninstallConfirmBtn.setText("卸载中...");

        adbExecutor.execute(new Runnable() {
            @Override
            public void run() {
                final LocalAdbClient.ShellResult res = LocalAdbClient.uninstallPackage(
                        PortalLauncherActivity.this, tlsPort, target.packageName);
                final boolean success = res.ok && res.output != null && res.output.contains("Success");
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing() || isDestroyed()) {
                            return;
                        }
                        hideUninstallModal();
                        if (success) {
                            refreshAll(false);
                            showBanner("已卸载 " + target.label, false);
                        } else {
                            String reason = (res.output != null && !res.output.trim().isEmpty())
                                    ? res.output.trim()
                                    : (res.error != null ? res.error : "未知错误");
                            showBanner("卸载失败：" + reason, true);
                        }
                    }
                });
            }
        });
    }

    private void showBanner(String message, boolean isError) {
        mainHandler.removeCallbacks(hideBannerRunnable);
        bannerView.setText(message);
        bannerView.setBackground(makeGlassRect(
                isError ? Color.parseColor("#DD5B1B1B") : Color.parseColor("#E61C1E24"),
                isError ? COLOR_ACCENT_RED : COLOR_BORDER_FOCUSED,
                dp(20),
                true));
        bannerView.setVisibility(View.VISIBLE);
        mainHandler.postDelayed(hideBannerRunnable, 3200L);
    }

    private void restartNsdDiscovery() {
        stopNsdDiscovery();
        startNsdDiscovery();
    }

    private void startNsdDiscovery() {
        if (nsdManager == null || nsdDiscovering) {
            return;
        }
        nsdListener = new NsdManager.DiscoveryListener() {
            @Override
            public void onDiscoveryStarted(String regType) {
                nsdDiscovering = true;
            }

            @Override
            public void onServiceFound(NsdServiceInfo serviceInfo) {
                if (serviceInfo == null) {
                    return;
                }
                try {
                    nsdManager.resolveService(serviceInfo, new NsdManager.ResolveListener() {
                        @Override
                        public void onResolveFailed(NsdServiceInfo si, int errorCode) {
                        }

                        @Override
                        public void onServiceResolved(NsdServiceInfo si) {
                            InetAddress host = si.getHost();
                            int port = si.getPort();
                            String localIp = PortalSystemHelper.getWifiIpAddress(PortalLauncherActivity.this);
                            if (port > 0 && (host == null || localIp == null || localIp.equals(host.getHostAddress()))) {
                                boolean portChanged = (discoveredTlsPort != port);
                                discoveredTlsPort = port;
                                PortalSystemHelper.setCachedAdbTlsPort(port);
                                mainHandler.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        updateTopStatus();
                                        if (portChanged || !localAdbAuthorized) {
                                            refreshRunningPackagesAsync(false);
                                        }
                                    }
                                });
                            }
                        }
                    });
                } catch (Exception e) {
                    Log.w(TAG, "NSD resolve failed", e);
                }
            }

            @Override
            public void onServiceLost(NsdServiceInfo serviceInfo) {
                discoveredTlsPort = -1;
                if (!PortalSystemHelper.isWifiAdbEnabled(PortalLauncherActivity.this)) {
                    localAdbAuthorized = false;
                    runningPackages.clear();
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            updateTopStatus();
                            populateRunningRow();
                            populateAppGrid();
                        }
                    });
                }
            }

            @Override
            public void onDiscoveryStopped(String serviceType) {
                nsdDiscovering = false;
            }

            @Override
            public void onStartDiscoveryFailed(String serviceType, int errorCode) {
                nsdDiscovering = false;
            }

            @Override
            public void onStopDiscoveryFailed(String serviceType, int errorCode) {
                nsdDiscovering = false;
            }
        };
        try {
            nsdManager.discoverServices(ADB_TLS_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, nsdListener);
        } catch (Exception e) {
            Log.w(TAG, "Failed to start NSD discovery", e);
        }
    }

    private void stopNsdDiscovery() {
        if (nsdManager != null && nsdListener != null && nsdDiscovering) {
            try {
                nsdManager.stopServiceDiscovery(nsdListener);
            } catch (Exception ignored) {
            }
        }
        nsdDiscovering = false;
        nsdListener = null;
    }

    private static int parsePort(String s) {
        if (s == null || s.isEmpty()) {
            return -1;
        }
        try {
            int p = Integer.parseInt(s);
            return p > 0 ? p : -1;
        } catch (NumberFormatException ignored) {
            return -1;
        }
    }

    private View createRoundedIconView(Drawable drawable, int sizePx, final int radiusPx) {
        FrameLayout container = new FrameLayout(this);
        container.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radiusPx);
            }
        });
        container.setClipToOutline(true);

        ImageView iv = new ImageView(this);
        iv.setImageDrawable(drawable);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        container.addView(iv, new FrameLayout.LayoutParams(sizePx, sizePx));
        return container;
    }

    private Drawable makeGlassRect(int fillColor, int radiusPx, boolean focused) {
        return LiquidGlassDrawable.card(fillColor, COLOR_BORDER_FOCUSED, radiusPx, focused);
    }

    private Drawable makeGlassRect(int fillColor, int glowColor, int radiusPx, boolean focused) {
        return LiquidGlassDrawable.card(fillColor, glowColor, radiusPx, focused);
    }

    private GradientDrawable makeRoundedRect(int fillColor, int strokeColor, int strokePx, int radiusPx) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fillColor);
        d.setCornerRadius(radiusPx);
        if (strokePx > 0) {
            d.setStroke(strokePx, strokeColor);
        }
        return d;
    }

    private FrameLayout buildPairingOverlay() {
        FrameLayout scrim = new FrameLayout(this);
        scrim.setBackgroundColor(Color.parseColor("#B8050912"));
        scrim.setClickable(true);
        scrim.setVisibility(View.GONE);
        scrim.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hidePairingModal();
            }
        });
        scrim.setFocusable(false);
        scrim.setFocusableInTouchMode(false);
        scrim.setDefaultFocusHighlightEnabled(false);

        LinearLayout dialog = new LinearLayout(this);
        dialog.setOrientation(LinearLayout.VERTICAL);
        dialog.setPadding(dp(24), dp(20), dp(24), dp(20));
        dialog.setClickable(true);
        dialog.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
            }
        });
        dialog.setFocusable(false);
        dialog.setFocusableInTouchMode(false);
        dialog.setDefaultFocusHighlightEnabled(false);
        dialog.setBackground(LiquidGlassDrawable.floatingPill(Color.parseColor("#EB181A1F"), dp(20)));

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView titleView = new TextView(this);
        titleView.setText("无线调试配对");
        titleView.setTextColor(COLOR_TEXT_PRIMARY);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        titleView.setTypeface(Typeface.DEFAULT_BOLD);
        titleRow.addView(titleView, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        pairingPortBadge = new TextView(this);
        pairingPortBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        pairingPortBadge.setPadding(dp(10), dp(4), dp(10), dp(4));
        pairingPortBadge.setText("等待系统配对端口...");
        pairingPortBadge.setTextColor(COLOR_TEXT_SECONDARY);
        pairingPortBadge.setBackground(LiquidGlassDrawable.floatingPill(COLOR_PANEL, dp(12)));
        titleRow.addView(pairingPortBadge, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        dialog.addView(titleRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView guideView = new TextView(this);
        guideView.setText("推荐：点下方绿色按钮（会发一条配对通知并自动打开开发者选项）→ 进入「无线调试 → 使用配对码配对」，无需切回，直接下拉通知栏输入 6 位配对码即可。");
        guideView.setTextColor(COLOR_TEXT_SECONDARY);
        guideView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        guideView.setLineSpacing(dp(2), 1f);
        LinearLayout.LayoutParams guideLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        guideLp.topMargin = dp(8);
        dialog.addView(guideView, guideLp);

        // Quick action buttons row: Notification Pairing + Open Developer Options
        LinearLayout quickRow = new LinearLayout(this);
        quickRow.setOrientation(LinearLayout.HORIZONTAL);
        quickRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams quickRowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        quickRowLp.topMargin = dp(14);

        pairingNotifBtn = buildPairingButton("发通知并打开开发者选项（推荐）", Color.parseColor("#2434D399"), COLOR_ACCENT_GREEN, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startNotificationPairing(true);
            }
        });
        LinearLayout.LayoutParams notifLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.4f);
        notifLp.rightMargin = dp(10);
        quickRow.addView(pairingNotifBtn, notifLp);

        pairingSettingsBtn = buildPairingButton("仅发配对通知", COLOR_CARD, COLOR_TEXT_PRIMARY, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startNotificationPairing(false);
            }
        });
        quickRow.addView(pairingSettingsBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.8f));
        dialog.addView(quickRow, quickRowLp);

        // Manual input fallback row
        TextView manualLabel = new TextView(this);
        manualLabel.setText("或手动输入配对端口与 6 位配对码（分屏/其他方式获取时使用）：");
        manualLabel.setTextColor(COLOR_TEXT_TERTIARY);
        manualLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        LinearLayout.LayoutParams mlLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mlLp.topMargin = dp(14);
        dialog.addView(manualLabel, mlLp);

        LinearLayout inputRow = new LinearLayout(this);
        inputRow.setOrientation(LinearLayout.HORIZONTAL);
        inputRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams inputRowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        inputRowLp.topMargin = dp(8);

        pairingPortInput = buildPairingInput("配对端口（如 39123）", 5);
        LinearLayout.LayoutParams portInLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        portInLp.rightMargin = dp(10);
        inputRow.addView(pairingPortInput, portInLp);

        pairingCodeInput = buildPairingInput("6 位配对码", 6);
        pairingCodeInput.setImeOptions(EditorInfo.IME_ACTION_DONE);
        pairingCodeInput.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int actionId, KeyEvent event) {
                if (actionId == EditorInfo.IME_ACTION_DONE) {
                    submitManualPairing();
                    return true;
                }
                return false;
            }
        });
        inputRow.addView(pairingCodeInput, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        dialog.addView(inputRow, inputRowLp);

        pairingStatusView = new TextView(this);
        pairingStatusView.setTextColor(COLOR_TEXT_SECONDARY);
        pairingStatusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        pairingStatusView.setVisibility(View.GONE);
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stLp.topMargin = dp(10);
        dialog.addView(pairingStatusView, stLp);

        LinearLayout footerRow = new LinearLayout(this);
        footerRow.setOrientation(LinearLayout.HORIZONTAL);
        footerRow.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams footerLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        footerLp.topMargin = dp(14);

        pairingCloseBtn = buildPairingButton("关闭", COLOR_PANEL, COLOR_TEXT_SECONDARY, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hidePairingModal();
            }
        });
        LinearLayout.LayoutParams closeLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        closeLp.rightMargin = dp(10);
        footerRow.addView(pairingCloseBtn, closeLp);

        pairingSubmitBtn = buildPairingButton("立即配对", Color.parseColor("#24FFFFFF"), COLOR_TEXT_PRIMARY, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                submitManualPairing();
            }
        });
        footerRow.addView(pairingSubmitBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        dialog.addView(footerRow, footerLp);

        FrameLayout.LayoutParams dlgLp = new FrameLayout.LayoutParams(
                dp(640), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        dlgLp.topMargin = dp(36);
        scrim.addView(dialog, dlgLp);
        return scrim;
    }

    private EditText buildPairingInput(String hint, int maxLen) {
        EditText et = new EditText(this);
        et.setHint(hint);
        et.setHintTextColor(COLOR_TEXT_TERTIARY);
        et.setTextColor(COLOR_TEXT_PRIMARY);
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        et.setSingleLine(true);
        et.setInputType(InputType.TYPE_CLASS_NUMBER);
        et.setFilters(new InputFilter[]{new InputFilter.LengthFilter(maxLen)});
        et.setPadding(dp(14), dp(10), dp(14), dp(10));
        et.setBackground(makeRoundedRect(Color.parseColor("#1AFFFFFF"), COLOR_BORDER, dp(1), dp(12)));
        et.setDefaultFocusHighlightEnabled(false);
        et.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override
            public void onFocusChange(View v, boolean hasFocus) {
                v.setBackground(makeRoundedRect(
                        hasFocus ? Color.parseColor("#24FFFFFF") : Color.parseColor("#1AFFFFFF"),
                        hasFocus ? COLOR_BORDER_FOCUSED : COLOR_BORDER,
                        dp(1), dp(12)));
            }
        });
        return et;
    }

    private TextView buildPairingButton(String label, final int bgColor, int textColor, View.OnClickListener listener) {
        TextView btn = new TextView(this);
        btn.setText(label);
        btn.setTextColor(textColor);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        btn.setTypeface(Typeface.DEFAULT_BOLD);
        btn.setGravity(Gravity.CENTER);
        btn.setPadding(dp(18), dp(10), dp(18), dp(10));
        btn.setClickable(true);
        btn.setFocusable(true);
        btn.setDefaultFocusHighlightEnabled(false);
        btn.setBackground(LiquidGlassDrawable.subtleCard(bgColor, dp(14)));
        btn.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override
            public void onFocusChange(View v, boolean hasFocus) {
                v.setBackground(hasFocus
                        ? makeGlassRect(COLOR_CARD_FOCUSED, dp(14), true)
                        : LiquidGlassDrawable.subtleCard(bgColor, dp(14)));
            }
        });
        btn.setOnClickListener(listener);
        return btn;
    }

    private boolean isPairingModalVisible() {
        return pairingOverlay != null && pairingOverlay.getVisibility() == View.VISIBLE;
    }

    private void requestDefaultPairingFocus() {
        if (pairingNotifBtn != null) {
            pairingNotifBtn.requestFocus();
        }
    }

    private void showPairingModal() {
        if (pairingOverlay == null) {
            return;
        }
        pairingInProgress = false;
        pairingCodeInput.setText("");
        if (localAdbAuthorized) {
            int p = getEffectiveTlsPort();
            setPairingStatus("当前本机无线 ADB 已就绪" + (p > 0 ? ("（端口 " + p + "）") : "") + "，如需重新配对可继续操作", false, true);
        } else {
            pairingStatusView.setVisibility(View.GONE);
        }
        updatePairingPortUi(AdbPairingNotificationHelper.getDiscoveredPairingPort());
        updatePairingActionState();
        AdbPairingNotificationHelper.setPortListener(new AdbPairingNotificationHelper.PairingPortListener() {
            @Override
            public void onPairingPortChanged(final int port) {
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (!isFinishing() && !isDestroyed()) {
                            updatePairingPortUi(port);
                        }
                    }
                });
            }
        });
        AdbPairingNotificationHelper.startPairingDiscovery(this, false);
        pairingOverlay.setVisibility(View.VISIBLE);
        requestDefaultPairingFocus();
    }

    private void hidePairingModal() {
        if (pairingOverlay == null) {
            return;
        }
        hideSoftKeyboard(pairingCodeInput);
        hideSoftKeyboard(pairingPortInput);
        pairingOverlay.setVisibility(View.GONE);
    }

    private void hideSoftKeyboard(View target) {
        if (target == null) {
            return;
        }
        try {
            InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.hideSoftInputFromWindow(target.getWindowToken(), 0);
            }
        } catch (Exception ignored) {
        }
    }

    private void updatePairingPortUi(int port) {
        if (pairingPortBadge == null) {
            return;
        }
        if (port > 0) {
            pairingPortBadge.setText("已发现配对端口 " + port);
            pairingPortBadge.setTextColor(COLOR_ACCENT_GREEN);
            pairingPortBadge.setBackground(LiquidGlassDrawable.floatingPill(Color.parseColor("#1834D399"), dp(12)));
            if (pairingPortInput != null && TextUtils.isEmpty(pairingPortInput.getText())) {
                pairingPortInput.setText(String.valueOf(port));
            }
        } else {
            pairingPortBadge.setText("等待系统配对端口...");
            pairingPortBadge.setTextColor(COLOR_TEXT_SECONDARY);
            pairingPortBadge.setBackground(LiquidGlassDrawable.floatingPill(COLOR_PANEL, dp(12)));
        }
    }

    private void updatePairingActionState() {
        if (pairingSubmitBtn != null) {
            pairingSubmitBtn.setEnabled(!pairingInProgress);
            pairingSubmitBtn.setText(pairingInProgress ? "配对中..." : "立即配对");
        }
    }

    private void setPairingStatus(String msg, boolean isError, boolean isSuccess) {
        if (pairingStatusView == null) {
            return;
        }
        pairingStatusView.setText(msg);
        pairingStatusView.setTextColor(isError ? COLOR_ACCENT_RED
                : (isSuccess ? COLOR_ACCENT_GREEN : COLOR_TEXT_PRIMARY));
        pairingStatusView.setVisibility(View.VISIBLE);
    }

    private void startNotificationPairing(boolean openDevSettings) {
        Log.i(TAG, "User triggered notification pairing (openDevSettings=" + openDevSettings + ")");
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            pairingAutoOpenDevSettings = openDevSettings;
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_POST_NOTIFICATIONS);
            return;
        }
        startNotificationPairingNow(openDevSettings);
    }

    private void startNotificationPairingNow(boolean openDevSettings) {
        AdbPairingNotificationHelper.startPairingDiscovery(this, true);
        setPairingStatus("配对通知已发送到通知栏！进入「无线调试 → 使用配对码配对」后，直接下拉通知栏输入 6 位码即可。", false, true);
        showBanner("配对通知已发送到通知栏", false);
        if (openDevSettings) {
            openDeveloperSettings();
        }
    }

    private void openDeveloperSettings() {
        try {
            Intent intent = new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
        } catch (Exception e) {
            try {
                Intent fallback = new Intent(Settings.ACTION_SETTINGS);
                fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(fallback);
            } catch (Exception ex) {
                setPairingStatus("当前系统未包含系统设置应用，无法直接跳转", true, false);
            }
        }
    }

    private void submitManualPairing() {
        if (pairingInProgress) {
            return;
        }
        String portStr = pairingPortInput != null ? pairingPortInput.getText().toString().trim() : "";
        String codeStr = pairingCodeInput != null ? pairingCodeInput.getText().toString().trim() : "";
        int port = parsePort(portStr);
        if (port <= 0) {
            port = AdbPairingNotificationHelper.getDiscoveredPairingPort();
        }
        if (port <= 0) {
            setPairingStatus("请填写 5 位配对端口（或先打开系统「使用配对码配对」自动获取）", true, false);
            return;
        }
        if (codeStr.length() < 6) {
            setPairingStatus("请输入完整的 6 位配对码", true, false);
            return;
        }
        hideSoftKeyboard(pairingCodeInput);
        pairingInProgress = true;
        updatePairingActionState();
        setPairingStatus("正在连接配对端口 " + port + " 并验证配对码...", false, false);
        AdbPairingNotificationHelper.runPairingAsync(this, port, codeStr, false);
    }

    private FrameLayout buildTouchpadOverlay() {
        FrameLayout scrim = new FrameLayout(this);
        scrim.setBackground(LiquidGlassDrawable.ambientBackdrop());
        scrim.setClickable(true);
        scrim.setVisibility(View.GONE);
        scrim.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
            }
        });
        scrim.setFocusable(false);
        scrim.setFocusableInTouchMode(false);
        scrim.setDefaultFocusHighlightEnabled(false);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(24), dp(16), dp(24), dp(16));

        // Top floating header
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(this);
        title.setText("USB 触控板");
        title.setTextColor(COLOR_TEXT_PRIMARY);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        topBar.addView(title, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        touchpadStatusPill = new TextView(this);
        touchpadStatusPill.setText("准备中...");
        touchpadStatusPill.setTextColor(COLOR_TEXT_SECONDARY);
        touchpadStatusPill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        touchpadStatusPill.setPadding(dp(12), dp(5), dp(12), dp(5));
        touchpadStatusPill.setBackground(LiquidGlassDrawable.floatingPill(COLOR_PANEL, dp(14)));
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stLp.leftMargin = dp(14);
        topBar.addView(touchpadStatusPill, stLp);

        topBar.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));

        TextView reconnectBtn = buildPairingButton("重连", COLOR_PANEL, COLOR_TEXT_PRIMARY, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (usbHidBridge != null) {
                    usbHidBridge.stop();
                    usbHidBridge.start();
                }
            }
        });
        LinearLayout.LayoutParams rcLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rcLp.rightMargin = dp(8);
        topBar.addView(reconnectBtn, rcLp);

        touchpadSensBtn = buildPairingButton("灵敏度 1.5x", COLOR_PANEL, COLOR_TEXT_PRIMARY, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                touchpadSensIndex = (touchpadSensIndex + 1) % TOUCHPAD_SENS_STEPS.length;
                float s = TOUCHPAD_SENS_STEPS[touchpadSensIndex];
                if (usbTouchpadView != null) {
                    usbTouchpadView.setSensitivity(s);
                }
                touchpadSensBtn.setText("灵敏度 " + s + "x");
            }
        });
        LinearLayout.LayoutParams sensLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sensLp.rightMargin = dp(8);
        topBar.addView(touchpadSensBtn, sensLp);

        TextView closeBtn = buildPairingButton("关闭", COLOR_CARD, COLOR_TEXT_PRIMARY, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hideTouchpadModal();
            }
        });
        topBar.addView(closeBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        col.addView(topBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Center official-style Obsidian Liquid Glass Touchpad Surface
        usbTouchpadView = new UsbTouchpadView(this, new UsbTouchpadView.Listener() {
            @Override
            public void onMove(int dx, int dy) {
                if (usbHidBridge != null) {
                    usbHidBridge.sendMove(dx, dy);
                }
            }

            @Override
            public void onWheel(int delta) {
                if (usbHidBridge != null) {
                    usbHidBridge.sendWheel(delta);
                }
            }

            @Override
            public void onClick(int buttonBit) {
                if (usbHidBridge != null) {
                    usbHidBridge.sendClick(buttonBit);
                }
            }

            @Override
            public void onDragStateChanged(boolean leftHeld) {
                if (leftHeld) {
                    touchpadHeldButtons |= UsbTouchpadView.BTN_LEFT;
                } else {
                    touchpadHeldButtons &= ~UsbTouchpadView.BTN_LEFT;
                }
                if (usbHidBridge != null) {
                    usbHidBridge.setButtons(touchpadHeldButtons);
                }
            }
        });
        LinearLayout.LayoutParams padLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        padLp.topMargin = dp(12);
        padLp.bottomMargin = dp(10);
        col.addView(usbTouchpadView, padLp);

        // PC Game shortcut key pill row (HID Keyboard Report ID 2: map/menu/Steam-bindable keys)
        LinearLayout keyRow = new LinearLayout(this);
        keyRow.setOrientation(LinearLayout.HORIZONTAL);
        keyRow.setGravity(Gravity.CENTER_VERTICAL);

        keyRow.addView(buildTouchpadShortcutKey("Tab 菜单", 0, UsbHidTouchpadBridge.KEY_TAB), shortcutKeyLp(true));
        keyRow.addView(buildTouchpadShortcutKey("M 地图", 0, UsbHidTouchpadBridge.KEY_M), shortcutKeyLp(true));
        keyRow.addView(buildTouchpadShortcutKey("Esc", 0, UsbHidTouchpadBridge.KEY_ESC), shortcutKeyLp(true));
        keyRow.addView(buildTouchpadShortcutKey("BackSpace", 0, UsbHidTouchpadBridge.KEY_BACKSPACE), shortcutKeyLp(true));
        keyRow.addView(buildTouchpadShortcutKey("F13 触控板", 0, UsbHidTouchpadBridge.KEY_F13), shortcutKeyLp(true));
        keyRow.addView(buildTouchpadShortcutKey("Alt+Tab", UsbHidTouchpadBridge.MOD_LEFT_ALT, UsbHidTouchpadBridge.KEY_TAB), shortcutKeyLp(false));

        LinearLayout.LayoutParams keyRowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        keyRowLp.bottomMargin = dp(10);
        col.addView(keyRow, keyRowLp);

        // Bottom physical-style mouse button strip (Left / Middle / Right) + gesture hints
        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView leftBtn = buildTouchpadMouseButton("左键", UsbTouchpadView.BTN_LEFT);
        LinearLayout.LayoutParams lbLp = new LinearLayout.LayoutParams(0, dp(48), 1.4f);
        lbLp.rightMargin = dp(10);
        btnRow.addView(leftBtn, lbLp);

        TextView midBtn = buildTouchpadMouseButton("中键", UsbTouchpadView.BTN_MIDDLE);
        LinearLayout.LayoutParams mbLp = new LinearLayout.LayoutParams(0, dp(48), 0.7f);
        mbLp.rightMargin = dp(10);
        btnRow.addView(midBtn, mbLp);

        TextView rightBtn = buildTouchpadMouseButton("右键", UsbTouchpadView.BTN_RIGHT);
        btnRow.addView(rightBtn, new LinearLayout.LayoutParams(0, dp(48), 1.4f));

        col.addView(btnRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView hint = new TextView(this);
        hint.setText("单指移动 / 轻点左键   •   双击按住拖拽   •   双指轻点右键 / 上下滚轮   •   三指中键");
        hint.setTextColor(COLOR_TEXT_SECONDARY);
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        hint.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hLp.topMargin = dp(8);
        col.addView(hint, hLp);

        scrim.addView(col, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return scrim;
    }

    private LinearLayout.LayoutParams shortcutKeyLp(boolean addRightMargin) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(38), 1f);
        if (addRightMargin) {
            lp.rightMargin = dp(8);
        }
        return lp;
    }

    private TextView buildTouchpadShortcutKey(String label, final int modifiers, final int hidUsage) {
        final TextView btn = new TextView(this);
        btn.setText(label);
        btn.setTextColor(COLOR_TEXT_PRIMARY);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        btn.setTypeface(Typeface.DEFAULT_BOLD);
        btn.setGravity(Gravity.CENTER);
        btn.setFocusable(false);
        btn.setDefaultFocusHighlightEnabled(false);
        btn.setBackground(LiquidGlassDrawable.floatingPill(COLOR_PANEL, dp(14)));
        btn.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, android.view.MotionEvent ev) {
                int act = ev.getActionMasked();
                if (act == android.view.MotionEvent.ACTION_DOWN) {
                    btn.setBackground(makeGlassRect(COLOR_CARD_FOCUSED, dp(14), true));
                    if (usbHidBridge != null) {
                        usbHidBridge.sendKeyTap(modifiers, hidUsage);
                    }
                    return true;
                } else if (act == android.view.MotionEvent.ACTION_UP
                        || act == android.view.MotionEvent.ACTION_CANCEL) {
                    btn.setBackground(LiquidGlassDrawable.floatingPill(COLOR_PANEL, dp(14)));
                    return true;
                }
                return false;
            }
        });
        return btn;
    }

    private TextView buildTouchpadMouseButton(String label, final int buttonBit) {
        final TextView btn = new TextView(this);
        btn.setText(label);
        btn.setTextColor(COLOR_TEXT_PRIMARY);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        btn.setTypeface(Typeface.DEFAULT_BOLD);
        btn.setGravity(Gravity.CENTER);
        btn.setFocusable(false);
        btn.setDefaultFocusHighlightEnabled(false);
        btn.setBackground(LiquidGlassDrawable.subtleCard(COLOR_CARD, dp(16)));
        btn.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, android.view.MotionEvent ev) {
                int act = ev.getActionMasked();
                if (act == android.view.MotionEvent.ACTION_DOWN) {
                    btn.setBackground(makeGlassRect(COLOR_CARD_FOCUSED, dp(16), true));
                    touchpadHeldButtons |= buttonBit;
                    if (usbHidBridge != null) {
                        usbHidBridge.setButtons(touchpadHeldButtons);
                    }
                    return true;
                } else if (act == android.view.MotionEvent.ACTION_UP
                        || act == android.view.MotionEvent.ACTION_CANCEL) {
                    btn.setBackground(LiquidGlassDrawable.subtleCard(COLOR_CARD, dp(16)));
                    touchpadHeldButtons &= ~buttonBit;
                    if (usbHidBridge != null) {
                        usbHidBridge.setButtons(touchpadHeldButtons);
                    }
                    return true;
                }
                return false;
            }
        });
        return btn;
    }

    private boolean isTouchpadModalVisible() {
        return touchpadOverlay != null && touchpadOverlay.getVisibility() == View.VISIBLE;
    }

    private void showTouchpadModal() {
        if (touchpadOverlay == null) {
            return;
        }
        touchpadHeldButtons = 0;
        if (usbHidBridge == null) {
            usbHidBridge = new UsbHidTouchpadBridge(
                    this,
                    new UsbHidTouchpadBridge.PortProvider() {
                        @Override
                        public int getPort() {
                            return getEffectiveTlsPort();
                        }

                        @Override
                        public void requestRediscover() {
                            mainHandler.post(new Runnable() {
                                @Override
                                public void run() {
                                    if (!isFinishing() && !isDestroyed()) {
                                        restartNsdDiscovery();
                                    }
                                }
                            });
                        }
                    },
                    new UsbHidTouchpadBridge.StatusListener() {
                        @Override
                        public void onStatus(boolean ready, boolean error, String text) {
                            if (touchpadStatusPill == null) {
                                return;
                            }
                            touchpadStatusPill.setText(text);
                            if (ready) {
                                touchpadStatusPill.setTextColor(COLOR_ACCENT_GREEN);
                                touchpadStatusPill.setBackground(
                                        LiquidGlassDrawable.floatingPill(Color.parseColor("#1834D399"), dp(14)));
                            } else if (error) {
                                touchpadStatusPill.setTextColor(COLOR_ACCENT_RED);
                                touchpadStatusPill.setBackground(
                                        LiquidGlassDrawable.floatingPill(COLOR_ACCENT_RED_BG, dp(14)));
                            } else {
                                touchpadStatusPill.setTextColor(Color.parseColor("#FCD34D"));
                                touchpadStatusPill.setBackground(
                                        LiquidGlassDrawable.floatingPill(Color.parseColor("#24F59E0B"), dp(14)));
                            }
                        }
                    });
        }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        touchpadOverlay.setVisibility(View.VISIBLE);
        usbHidBridge.start();
    }

    private void hideTouchpadModal() {
        if (touchpadOverlay == null) {
            return;
        }
        touchpadHeldButtons = 0;
        if (usbHidBridge != null) {
            usbHidBridge.stop();
        }
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        touchpadOverlay.setVisibility(View.GONE);
    }

    private int dp(int value) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics()));
    }
}
