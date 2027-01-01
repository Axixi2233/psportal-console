package cn.axi.psportal;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Log;
import android.util.TypedValue;
import android.view.ContextThemeWrapper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.WindowManager;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * PS Portal native-style right-edge Quick Menu overlay hosted inside PortalHotkeyService
 * via TYPE_ACCESSIBILITY_OVERLAY (no extra SYSTEM_ALERT_WINDOW permission required).
 *
 * - Provides an invisible top-right edge swipe strip on Portal Console and all third-party apps
 *   (automatically hidden when Sony's native qmaster / systemui is in the foreground so the stock
 *   Quick Menu swipe continues working untouched).
 * - Visual style aligns with PS Portal's native Quick Menu: 324dp dark midnight panel, top clock
 *   + Wi-Fi + battery bar, rounded dark cards with signature white focus outline, and real-time
 *   brightness & volume sliders with full touch + DualSense D-pad support.
 */
final class PortalQuickMenuOverlay {
    private static final String TAG = "PortalQuickMenu";

    private static final int PANEL_WIDTH_DP = 408;
    private static final int EDGE_WIDTH_DP = 16;
    private static final int EDGE_HEIGHT_DP = 152;

    private static final int COLOR_SCRIM = Color.parseColor("#9E08090B");
    private static final int COLOR_CARD_BG = Color.parseColor("#10FFFFFF");
    private static final int COLOR_CARD_FOCUSED = Color.parseColor("#24FFFFFF");
    private static final int COLOR_FOCUS_RING = Color.parseColor("#FFFFFF");
    private static final int COLOR_TEXT_PRIMARY = Color.parseColor("#F5F6F8");
    private static final int COLOR_TEXT_MUTED = Color.parseColor("#9297A3");
    private static final int COLOR_ACCENT_BLUE = Color.parseColor("#D4DAE6");
    private static final int COLOR_ACCENT_GREEN = Color.parseColor("#4ADE80");

    interface FallbackCallback {
        void onNotice(String message, boolean isError);
        void onStateChanged();
        void onOpenWifiManager();
        void onOpenTouchpad();
    }

    private final Context appContext;
    private final PortalHotkeyService service;
    private final FrameLayout embeddedHost;
    private final FallbackCallback fallbackCallback;
    private final Context themedContext;
    private final WindowManager windowManager;
    private final AudioManager audioManager;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final SimpleDateFormat clockFormat = new SimpleDateFormat("HH:mm", Locale.getDefault());
    private long lastPermissionNoticeAtMs;

    private View edgeStripView;
    private WindowManager.LayoutParams edgeStripLayoutParams;
    private boolean edgeStripAttached;
    private boolean edgeStripPassingThrough;
    private boolean edgeTriggerAllowed = true;
    private String currentForegroundPackage = "";

    private final Runnable restoreEdgeStripTouchableRunnable = new Runnable() {
        @Override
        public void run() {
            restoreEdgeStripTouchable();
        }
    };

    private FrameLayout overlayRoot;
    private WindowManager.LayoutParams panelWindowParams;
    private View scrimView;
    private FrameLayout panelShell;
    private LinearLayout panelView;
    private boolean panelAttached;
    private boolean panelVisible;
    private boolean panelAnimatingOut;
    private boolean focusTemporarilyReleased;

    private final Runnable restorePanelFocusRunnable = new Runnable() {
        @Override
        public void run() {
            restorePanelFocus();
        }
    };

    private TextView clockView;
    private WifiIconView wifiIconView;
    private TextView batteryTextView;
    private BatteryIconView batteryIconView;

    private LinearLayout brightnessCard;
    private PsSliderView brightnessSlider;
    private TextView brightnessValueView;

    private LinearLayout volumeCard;
    private PsIconView volumeIconView;
    private PsSliderView volumeSlider;
    private TextView volumeValueView;

    private View appListEntryRow;
    private TextView appListCountView;
    private View perfModeRow;
    private TextView perfModeValueView;
    private View consoleRow;
    private View usbModeRow;
    private TextView wifiNetValueView;
    private TextView wifiAdbValueView;
    private TextView usbModeValueView;
    private TextView timeoutValueView;
    private TextView captiveValueView;

    private ScrollView mainMenuScroll;
    private LinearLayout appListPage;
    private LinearLayout appListContainer;
    private View appListBackRow;
    private TextView appListHeaderCount;
    private TextView panelNoticeView;
    private TextView bottomHintView;
    private boolean inAppListSubmenu;
    private List<PortalSystemHelper.AppEntry> cachedApps = Collections.emptyList();
    private final ExecutorService appLoaderExecutor = Executors.newSingleThreadExecutor();
    private final Runnable hideNoticeRunnable = new Runnable() {
        @Override
        public void run() {
            if (panelNoticeView != null) {
                panelNoticeView.setVisibility(View.GONE);
            }
        }
    };

    private final PortalSystemHelper.UsbModeStateListener usbModeStateListener =
            new PortalSystemHelper.UsbModeStateListener() {
                @Override
                public void onUsbModeStateChanged() {
                    if (panelVisible) {
                        refreshDynamicState();
                    }
                }
            };

    private int maxMusicVolume = 15;

    private final Runnable refreshClockRunnable = new Runnable() {
        @Override
        public void run() {
            if (!panelVisible) {
                return;
            }
            refreshDynamicState();
            mainHandler.postDelayed(this, 10_000L);
        }
    };

    PortalQuickMenuOverlay(PortalHotkeyService service) {
        this.appContext = service;
        this.service = service;
        this.embeddedHost = null;
        this.fallbackCallback = null;
        this.themedContext = new ContextThemeWrapper(service, android.R.style.Theme_DeviceDefault_NoActionBar);
        this.windowManager = (WindowManager) service.getSystemService(Context.WINDOW_SERVICE);
        this.audioManager = (AudioManager) service.getSystemService(Context.AUDIO_SERVICE);
        if (audioManager != null) {
            int max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            if (max > 0) {
                maxMusicVolume = max;
            }
        }
    }

    /**
     * Embedded in-Activity fallback mode when AccessibilityService is not yet connected
     * (e.g. before ADB initialization or during cold-boot rebind).
     */
    PortalQuickMenuOverlay(Context activityContext, FrameLayout embeddedHost, FallbackCallback callback) {
        this.appContext = activityContext;
        this.service = null;
        this.embeddedHost = embeddedHost;
        this.fallbackCallback = callback;
        this.currentForegroundPackage = activityContext.getPackageName();
        this.themedContext = activityContext;
        this.windowManager = null;
        this.audioManager = (AudioManager) activityContext.getSystemService(Context.AUDIO_SERVICE);
        if (audioManager != null) {
            int max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            if (max > 0) {
                maxMusicVolume = max;
            }
        }
    }

    void attach() {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                ensureEdgeStripAttached();
                updateEdgeStripVisibility();
            }
        });
    }

    void destroy() {
        mainHandler.removeCallbacksAndMessages(null);
        dismissImmediate();
        detachEdgeStrip();
        appLoaderExecutor.shutdownNow();
    }

    void onForegroundPackageChanged(final String packageName) {
        if (packageName == null || packageName.isEmpty()) {
            return;
        }
        // Ignore transient system overlays / IMEs that do not replace the user app.
        if ("android".equals(packageName)
                || "com.android.systemui".equals(packageName)
                || (Build.VERSION.SDK_INT >= 35 && "com.playstation.qlite.systemui".equals(packageName))
                || packageName.startsWith("jp.co.omronsoft.")) {
            return;
        }
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                currentForegroundPackage = packageName;
                // On stock Android 13, Qmaster/SystemUI own the top-right swipe; on Android 15 (Qmaster 8.0),
                // Sony moved its menu to the PS button, so keep our top-right swipe strip always enabled.
                boolean isSonyNative = Build.VERSION.SDK_INT < 35
                        && (PortalSystemHelper.STOCK_HOME_PACKAGE.equals(packageName)
                        || "com.playstation.qlite.systemui".equals(packageName));
                edgeTriggerAllowed = !isSonyNative;
                updateEdgeStripVisibility();
            }
        });
    }

    boolean isVisible() {
        return panelVisible;
    }

    void show() {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                showOnMainThread();
            }
        });
    }

    void dismiss() {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                dismissAnimated();
            }
        });
    }

    private void ensureEdgeStripAttached() {
        if (edgeStripAttached || windowManager == null) {
            return;
        }
        final View strip = new View(themedContext);
        strip.setBackgroundColor(Color.TRANSPARENT);
        strip.setOnTouchListener(new EdgeSwipeTouchListener());
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            strip.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
                @Override
                public void onLayoutChange(View v, int left, int top, int right, int bottom,
                                           int oldLeft, int oldTop, int oldRight, int oldBottom) {
                    int w = right - left;
                    int h = bottom - top;
                    if (w > 0 && h > 0) {
                        v.setSystemGestureExclusionRects(Collections.singletonList(new Rect(0, 0, w, h)));
                    }
                }
            });
        }

        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                dp(EDGE_WIDTH_DP),
                dp(EDGE_HEIGHT_DP),
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.END;
        lp.x = 0;
        lp.y = 0;

        try {
            windowManager.addView(strip, lp);
            edgeStripView = strip;
            edgeStripLayoutParams = lp;
            edgeStripAttached = true;
            edgeStripPassingThrough = false;
        } catch (Exception e) {
            Log.w(TAG, "Failed to attach top-right edge swipe strip", e);
        }
    }

    private void detachEdgeStrip() {
        mainHandler.removeCallbacks(restoreEdgeStripTouchableRunnable);
        if (edgeStripAttached && edgeStripView != null && windowManager != null) {
            try {
                windowManager.removeViewImmediate(edgeStripView);
            } catch (Exception ignored) {
            }
        }
        edgeStripView = null;
        edgeStripLayoutParams = null;
        edgeStripAttached = false;
        edgeStripPassingThrough = false;
    }

    private void forwardGestureThroughEdgeStrip(final float startX, final float startY,
                                                final float endX, final float endY,
                                                final long durationMs) {
        if (service == null || !edgeStripAttached || edgeStripView == null
                || edgeStripLayoutParams == null || windowManager == null
                || edgeStripPassingThrough || panelVisible) {
            return;
        }
        edgeStripPassingThrough = true;
        edgeStripLayoutParams.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        try {
            windowManager.updateViewLayout(edgeStripView, edgeStripLayoutParams);
        } catch (Exception e) {
            edgeStripLayoutParams.flags &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
            edgeStripPassingThrough = false;
            return;
        }

        mainHandler.removeCallbacks(restoreEdgeStripTouchableRunnable);
        mainHandler.postDelayed(restoreEdgeStripTouchableRunnable, durationMs + 260L);

        // Wait briefly so SurfaceFlinger/InputDispatcher commits FLAG_NOT_TOUCHABLE
        // before injecting the tap/stroke directly onto the underlying app.
        mainHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (service == null || !edgeStripPassingThrough) {
                    restoreEdgeStripTouchable();
                    return;
                }
                Path path = new Path();
                path.moveTo(startX, startY);
                if (Math.hypot(endX - startX, endY - startY) >= 2f) {
                    path.lineTo(endX, endY);
                }
                GestureDescription gesture = new GestureDescription.Builder()
                        .addStroke(new GestureDescription.StrokeDescription(path, 0L, durationMs))
                        .build();
                boolean dispatched = false;
                try {
                    dispatched = service.dispatchGesture(gesture,
                            new AccessibilityService.GestureResultCallback() {
                                @Override
                                public void onCompleted(GestureDescription gestureDescription) {
                                    restoreEdgeStripTouchable();
                                }

                                @Override
                                public void onCancelled(GestureDescription gestureDescription) {
                                    restoreEdgeStripTouchable();
                                }
                            }, mainHandler);
                } catch (Exception e) {
                    Log.w(TAG, "Failed to pass touch through top-right edge strip", e);
                }
                if (!dispatched) {
                    restoreEdgeStripTouchable();
                }
            }
        }, 24L);
    }

    private void restoreEdgeStripTouchable() {
        mainHandler.removeCallbacks(restoreEdgeStripTouchableRunnable);
        if (!edgeStripPassingThrough) {
            return;
        }
        edgeStripPassingThrough = false;
        if (edgeStripAttached && edgeStripView != null && edgeStripLayoutParams != null && windowManager != null) {
            edgeStripLayoutParams.flags &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
            try {
                windowManager.updateViewLayout(edgeStripView, edgeStripLayoutParams);
            } catch (Exception ignored) {
            }
        }
    }

    private void updateEdgeStripVisibility() {
        if (!edgeStripAttached || edgeStripView == null) {
            return;
        }
        int target = (edgeTriggerAllowed && !panelVisible) ? View.VISIBLE : View.GONE;
        if (edgeStripView.getVisibility() != target) {
            edgeStripView.setVisibility(target);
        }
    }

    private void showOnMainThread() {
        if (embeddedHost == null && windowManager == null) {
            return;
        }
        if (panelVisible && !panelAnimatingOut) {
            refreshDynamicState();
            return;
        }
        if (panelAttached) {
            dismissImmediate();
        }

        overlayRoot = buildQuickMenuOverlay();
        focusTemporarilyReleased = false;

        if (embeddedHost != null) {
            embeddedHost.setVisibility(View.VISIBLE);
            embeddedHost.addView(overlayRoot, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            panelAttached = true;
            panelVisible = true;
            panelAnimatingOut = false;
            refreshDynamicState();
        } else {
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                            | WindowManager.LayoutParams.FLAG_FULLSCREEN,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.START;
            panelWindowParams = lp;

            try {
                windowManager.addView(overlayRoot, lp);
                panelAttached = true;
                panelVisible = true;
                panelAnimatingOut = false;
                refreshDynamicState();
                updateEdgeStripVisibility();
            } catch (Exception e) {
                Log.w(TAG, "Failed to show Quick Menu overlay", e);
                overlayRoot = null;
                panelAttached = false;
                panelVisible = false;
                return;
            }
        }

        final int widthPx = dp(PANEL_WIDTH_DP);
        scrimView.setAlpha(0f);
        panelShell.setTranslationX(widthPx);
        scrimView.animate().alpha(1f).setDuration(180L).start();
        panelShell.animate()
                .translationX(0f)
                .setDuration(210L)
                .setInterpolator(new DecelerateInterpolator(2.0f))
                .start();

        if (brightnessCard != null) {
            brightnessCard.post(new Runnable() {
                @Override
                public void run() {
                    if (brightnessCard != null) {
                        brightnessCard.requestFocus();
                    }
                }
            });
        }

        mainHandler.removeCallbacks(refreshClockRunnable);
        mainHandler.postDelayed(refreshClockRunnable, 10_000L);
        PortalSystemHelper.addUsbModeStateListener(usbModeStateListener);
        PortalSystemHelper.refreshQhenStateAsync(appContext, new Runnable() {
            @Override
            public void run() {
                if (panelVisible) {
                    refreshDynamicState();
                }
            }
        });
        preloadAppsForSubmenu();
    }

    private void dismissAnimated() {
        if (!panelAttached || overlayRoot == null || panelAnimatingOut) {
            return;
        }
        panelAnimatingOut = true;
        mainHandler.removeCallbacks(refreshClockRunnable);
        final int widthPx = dp(PANEL_WIDTH_DP);
        scrimView.animate().alpha(0f).setDuration(140L).start();
        panelShell.animate()
                .translationX(widthPx)
                .setDuration(160L)
                .setInterpolator(new AccelerateInterpolator(1.6f))
                .withEndAction(new Runnable() {
                    @Override
                    public void run() {
                        dismissImmediate();
                    }
                })
                .start();
    }

    void dismissImmediate() {
        PortalSystemHelper.removeUsbModeStateListener(usbModeStateListener);
        mainHandler.removeCallbacks(refreshClockRunnable);
        mainHandler.removeCallbacks(restorePanelFocusRunnable);
        mainHandler.removeCallbacks(hideNoticeRunnable);
        focusTemporarilyReleased = false;
        inAppListSubmenu = false;
        if (panelAttached && overlayRoot != null) {
            if (embeddedHost != null) {
                embeddedHost.removeView(overlayRoot);
                embeddedHost.setVisibility(View.GONE);
            } else if (windowManager != null) {
                try {
                    windowManager.removeViewImmediate(overlayRoot);
                } catch (Exception ignored) {
                }
            }
        }
        overlayRoot = null;
        panelWindowParams = null;
        scrimView = null;
        panelShell = null;
        panelView = null;
        mainMenuScroll = null;
        appListPage = null;
        appListContainer = null;
        appListBackRow = null;
        appListHeaderCount = null;
        panelNoticeView = null;
        bottomHintView = null;
        appListEntryRow = null;
        appListCountView = null;
        perfModeRow = null;
        perfModeValueView = null;
        panelAttached = false;
        panelVisible = false;
        panelAnimatingOut = false;
        updateEdgeStripVisibility();
    }

    boolean handleEmbeddedKeyEvent(KeyEvent event) {
        if (!panelVisible || overlayRoot == null || event == null) {
            return false;
        }
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            int code = event.getKeyCode();
            if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_BUTTON_B) {
                if (inAppListSubmenu) {
                    hideAppListSubmenu();
                    return true;
                }
                dismissAnimated();
                return true;
            }
            View focused = overlayRoot.findFocus();
            if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (inAppListSubmenu) {
                    return true;
                }
                int dir = (code == KeyEvent.KEYCODE_DPAD_RIGHT) ? 1 : -1;
                if (focused == brightnessCard) {
                    stepBrightness(dir);
                    return true;
                }
                if (focused == volumeCard) {
                    stepVolume(dir);
                    return true;
                }
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (focused == null) {
                    View fallback = inAppListSubmenu ? appListBackRow : brightnessCard;
                    if (fallback != null) {
                        fallback.requestFocus();
                    }
                    return true;
                }
                int dir = (code == KeyEvent.KEYCODE_DPAD_DOWN) ? View.FOCUS_DOWN : View.FOCUS_UP;
                View next = focused.focusSearch(dir);
                if (next == null || !isViewDescendant(next, overlayRoot)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isViewDescendant(View child, ViewGroup ancestor) {
        if (child == null || ancestor == null) {
            return false;
        }
        android.view.ViewParent p = child.getParent();
        while (p != null) {
            if (p == ancestor) {
                return true;
            }
            p = p.getParent();
        }
        return false;
    }

    private void notifyUser(String message, boolean isError) {
        if (fallbackCallback != null) {
            fallbackCallback.onNotice(message, isError);
        }
        if (panelNoticeView != null && message != null && !message.isEmpty()) {
            panelNoticeView.setText(message);
            panelNoticeView.setTextColor(isError ? Color.parseColor("#FCA5A5") : COLOR_ACCENT_GREEN);
            panelNoticeView.setBackground(LiquidGlassDrawable.floatingPill(
                    isError ? Color.parseColor("#2A7F1D1D") : Color.parseColor("#2414532D"), dp(12)));
            panelNoticeView.setVisibility(View.VISIBLE);
            mainHandler.removeCallbacks(hideNoticeRunnable);
            mainHandler.postDelayed(hideNoticeRunnable, 2800L);
        }
    }

    private void notifyPermissionThrottled(String message) {
        long now = android.os.SystemClock.uptimeMillis();
        if (now - lastPermissionNoticeAtMs > 1800L) {
            lastPermissionNoticeAtMs = now;
            notifyUser(message, true);
        }
    }

    /**
     * Send Android Back to the underlying app WITHOUT closing the Quick Menu sidebar.
     * Temporarily drops window focus (FLAG_NOT_FOCUSABLE) so GLOBAL_ACTION_BACK routes
     * to the app underneath, then restores focus shortly after for DualSense navigation.
     */
    private void dispatchBackToUnderlyingApp() {
        if (embeddedHost != null) {
            if (!PortalHotkeyService.performBackAction()) {
                notifyUser("无障碍服务未连接，请先通过 ADB 初始化启用系统返回键", true);
            }
            return;
        }
        if (!panelAttached || overlayRoot == null || panelWindowParams == null || windowManager == null) {
            PortalHotkeyService.performBackAction();
            return;
        }
        mainHandler.removeCallbacks(restorePanelFocusRunnable);
        if (!focusTemporarilyReleased) {
            panelWindowParams.flags |= WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
            try {
                windowManager.updateViewLayout(overlayRoot, panelWindowParams);
                focusTemporarilyReleased = true;
            } catch (Exception e) {
                Log.w(TAG, "Failed to temporarily release overlay focus for Back", e);
            }
        }
        mainHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                PortalHotkeyService.performBackAction();
            }
        }, 40L);
        mainHandler.postDelayed(restorePanelFocusRunnable, 260L);
    }

    private void restorePanelFocus() {
        if (!focusTemporarilyReleased || !panelAttached || overlayRoot == null
                || panelWindowParams == null || windowManager == null) {
            focusTemporarilyReleased = false;
            return;
        }
        panelWindowParams.flags &= ~WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
        try {
            windowManager.updateViewLayout(overlayRoot, panelWindowParams);
        } catch (Exception e) {
            Log.w(TAG, "Failed to restore overlay focus after Back", e);
        }
        focusTemporarilyReleased = false;
    }

    private FrameLayout buildQuickMenuOverlay() {
        FrameLayout root = new FrameLayout(themedContext) {
            @Override
            public boolean dispatchKeyEvent(KeyEvent event) {
                if (event.getAction() == KeyEvent.ACTION_DOWN) {
                    int code = event.getKeyCode();
                    if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_BUTTON_B) {
                        if (inAppListSubmenu) {
                            hideAppListSubmenu();
                            return true;
                        }
                        dismissAnimated();
                        return true;
                    }
                    if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                        if (inAppListSubmenu) {
                            return true;
                        }
                        View focused = findFocus();
                        int dir = (code == KeyEvent.KEYCODE_DPAD_RIGHT) ? 1 : -1;
                        if (focused == brightnessCard) {
                            stepBrightness(dir);
                            return true;
                        }
                        if (focused == volumeCard) {
                            stepVolume(dir);
                            return true;
                        }
                    }
                }
                return super.dispatchKeyEvent(event);
            }
        };

        // Dimmed left scrim; tapping outside closes the sidebar.
        scrimView = new View(themedContext);
        scrimView.setBackgroundColor(COLOR_SCRIM);
        scrimView.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissAnimated();
            }
        });
        scrimView.setFocusable(false);
        scrimView.setFocusableInTouchMode(false);
        scrimView.setDefaultFocusHighlightEnabled(false);
        root.addView(scrimView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Right-docked Liquid Glass sidebar panel (324dp ~= 567px).
        panelView = new LinearLayout(themedContext);
        panelView.setOrientation(LinearLayout.VERTICAL);
        panelView.setBackground(LiquidGlassDrawable.drawerPanel());
        panelView.setClickable(true);
        panelView.setFocusable(false);
        panelView.setFocusableInTouchMode(false);
        panelView.setDefaultFocusHighlightEnabled(false);
        panelView.setOnTouchListener(new PanelSwipeCloseTouchListener());

        panelShell = new FrameLayout(themedContext);
        panelShell.addView(panelView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 1. Top status bar matching PS Portal native Quick Menu: [16:11] ... [WiFi 46% Battery]
        LinearLayout topBar = new LinearLayout(themedContext);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(dp(22), dp(14), dp(22), dp(12));

        clockView = new TextView(themedContext);
        clockView.setTextColor(COLOR_TEXT_PRIMARY);
        clockView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        clockView.setTypeface(Typeface.DEFAULT_BOLD);
        topBar.addView(clockView);

        View topSpacer = new View(themedContext);
        topBar.addView(topSpacer, new LinearLayout.LayoutParams(0, 1, 1f));

        wifiIconView = new WifiIconView(themedContext);
        LinearLayout.LayoutParams wifiLp = new LinearLayout.LayoutParams(dp(18), dp(14));
        wifiLp.rightMargin = dp(10);
        topBar.addView(wifiIconView, wifiLp);

        batteryTextView = new TextView(themedContext);
        batteryTextView.setTextColor(COLOR_TEXT_PRIMARY);
        batteryTextView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        LinearLayout.LayoutParams batTextLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        batTextLp.rightMargin = dp(6);
        topBar.addView(batteryTextView, batTextLp);

        batteryIconView = new BatteryIconView(themedContext);
        topBar.addView(batteryIconView, new LinearLayout.LayoutParams(dp(25), dp(13)));

        panelView.addView(topBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 2. Content host holding Main Menu scroll & App List submenu page
        FrameLayout contentHost = new FrameLayout(themedContext);

        mainMenuScroll = new ScrollView(themedContext);
        mainMenuScroll.setVerticalScrollBarEnabled(false);
        mainMenuScroll.setFocusable(false);
        mainMenuScroll.setDefaultFocusHighlightEnabled(false);

        LinearLayout cards = new LinearLayout(themedContext);
        cards.setOrientation(LinearLayout.VERTICAL);
        cards.setPadding(dp(18), dp(2), dp(18), dp(6));

        // Card 1: Brightness slider (aligned with PS Portal native brightness card)
        brightnessCard = createSliderCard(PsIconView.ICON_SUN, true);
        cards.addView(brightnessCard, cardMargins());

        // Card 2: Media Volume slider
        volumeCard = createSliderCard(PsIconView.ICON_VOLUME, false);
        cards.addView(volumeCard, cardMargins());

        // Card 2b: App List submenu entry (native-style secondary app launcher for Qmaster & all apps)
        LinearLayout appListCard = createActionCardWithValue(
                PsIconView.ICON_GRID,
                "应用列表",
                COLOR_ACCENT_BLUE,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        showAppListSubmenu();
                    }
                });
        appListEntryRow = appListCard;
        appListCountView = (TextView) appListCard.getTag();
        appListCountView.setText("全部 ›");
        cards.addView(appListCard, cardMargins());

        // Card 2c: Q-HEN Android 15 Performance Mode toggle (CPU/GPU clock pinning)
        LinearLayout perfCard = createActionCardWithValue(
                PsIconView.ICON_PERF,
                "性能模式",
                COLOR_TEXT_MUTED,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (PortalSystemHelper.isPerfModeSwitching()) {
                            notifyUser("性能模式正在切换中，请稍候", false);
                            return;
                        }
                        final boolean nextPerf = !PortalSystemHelper.isPerfModeEnabled();
                        notifyUser(nextPerf ? "正在开启性能模式..." : "正在切回均衡模式...", false);
                        PortalSystemHelper.setPerfModeAsync(
                                appContext,
                                nextPerf,
                                new PortalSystemHelper.PerfModeCallback() {
                                    @Override
                                    public void onComplete(boolean ok, boolean perfEnabled, String message) {
                                        notifyUser(message, !ok);
                                        refreshDynamicState();
                                    }
                                });
                        refreshDynamicState();
                    }
                });
        perfModeRow = perfCard;
        perfModeValueView = (TextView) perfCard.getTag();
        perfModeRow.setVisibility(PortalSystemHelper.isPerfModeSupported() ? View.VISIBLE : View.GONE);
        cards.addView(perfCard, cardMargins());

        // Card 3: Portal Console shortcut (shown when currently in another app like Qmaster/RemoteLight/Moonlight)
        consoleRow = createActionCard(PsIconView.ICON_SLIDERS, "Portal 控制台", null, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissImmediate();
                if (service != null) {
                    service.openConsoleActivity();
                }
            }
        });
        cards.addView(consoleRow, cardMargins());

        // Card 3b: Wi-Fi network switcher (works even on signed-out PS Portal without Sony Settings)
        LinearLayout wifiNetCard = createActionCardWithValue(
                PsIconView.ICON_WIFI,
                "Wi-Fi 网络",
                COLOR_ACCENT_GREEN,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        dismissImmediate();
                        if (fallbackCallback != null) {
                            fallbackCallback.onOpenWifiManager();
                        } else if (service != null) {
                            service.openWifiManager();
                        }
                    }
                });
        wifiNetValueView = (TextView) wifiNetCard.getTag();
        cards.addView(wifiNetCard, cardMargins());

        // Card 4: Wireless ADB toggle
        LinearLayout wifiAdbCard = createActionCardWithValue(
                PsIconView.ICON_ADB,
                "无线 ADB",
                COLOR_ACCENT_GREEN,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (!PortalSystemHelper.hasWriteSecureSettings(appContext)) {
                            notifyUser("缺少 WRITE_SECURE_SETTINGS 授权，请先通过 ADB 初始化", true);
                            return;
                        }
                        boolean next = !PortalSystemHelper.isWifiAdbEnabled(appContext);
                        if (PortalSystemHelper.setWifiAdbEnabled(appContext, next)) {
                            PortalPrefs.setAutoWifiAdbEnabled(appContext, next);
                            if (fallbackCallback != null) {
                                fallbackCallback.onStateChanged();
                            }
                        } else {
                            notifyUser("切换无线 ADB 失败", true);
                        }
                        refreshDynamicState();
                    }
                });
        wifiAdbValueView = (TextView) wifiAdbCard.getTag();
        cards.addView(wifiAdbCard, cardMargins());

        // Card 4b: USB-C mode toggle (DualSense host mode <-> USB-C wired ADB peripheral mode)
        LinearLayout usbModeCard = createActionCardWithValue(
                PsIconView.ICON_USB,
                "USB 模式",
                COLOR_TEXT_MUTED,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (PortalSystemHelper.isUsbModeSwitching()) {
                            notifyUser("USB 模式正在切换中，请稍候", false);
                            return;
                        }
                        final boolean nextDeviceMode = !PortalSystemHelper.isUsbDeviceModeEnabled();
                        notifyUser(nextDeviceMode
                                ? "正在切至 USB 有线 ADB（内置手柄将暂断）..."
                                : "正在切回手柄模式...", false);
                        PortalSystemHelper.setUsbDeviceModeAsync(
                                appContext,
                                nextDeviceMode,
                                new PortalSystemHelper.UsbModeCallback() {
                                    @Override
                                    public void onComplete(
                                            boolean ok,
                                            boolean deviceMode,
                                            boolean configured,
                                            String message) {
                                        notifyUser(message, !ok);
                                        if (fallbackCallback != null) {
                                            fallbackCallback.onStateChanged();
                                        }
                                        refreshDynamicState();
                                    }
                                });
                        refreshDynamicState();
                    }
                });
        usbModeRow = usbModeCard;
        usbModeValueView = (TextView) usbModeCard.getTag();
        usbModeRow.setVisibility(PortalSystemHelper.isUsbModeSwitchSupported() ? View.VISIBLE : View.GONE);
        cards.addView(usbModeCard, cardMargins());

        // Card 4c: USB-C PC Touchpad (uses Linux USB Gadget HID /dev/hidg0)
        LinearLayout touchpadCard = createActionCardWithValue(
                PsIconView.ICON_TOUCHPAD,
                "USB 触控板",
                COLOR_TEXT_MUTED,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        dismissImmediate();
                        if (fallbackCallback != null) {
                            fallbackCallback.onOpenTouchpad();
                        } else {
                            try {
                                Intent intent = new Intent(appContext, PortalLauncherActivity.class);
                                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                                intent.putExtra(PortalLauncherActivity.EXTRA_OPEN_TOUCHPAD_MODAL, true);
                                appContext.startActivity(intent);
                            } catch (Exception e) {
                                notifyUser("无法打开 USB 触控板", true);
                            }
                        }
                    }
                });
        ((TextView) touchpadCard.getTag()).setText("连 PC 控鼠标");
        cards.addView(touchpadCard, cardMargins());

        // Card 5: Screen timeout toggle
        LinearLayout timeoutCard = createActionCardWithValue(
                PsIconView.ICON_CLOCK,
                "息屏时长",
                COLOR_ACCENT_BLUE,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (!PortalSystemHelper.hasWriteSettings(appContext)) {
                            notifyUser("缺少 WRITE_SETTINGS 授权，请先通过 ADB 初始化", true);
                            return;
                        }
                        int current = PortalSystemHelper.getScreenOffTimeoutMs(appContext);
                        int next = PortalSystemHelper.nextTimeoutMs(current);
                        if (PortalSystemHelper.setScreenOffTimeoutMs(appContext, next)) {
                            PortalPrefs.setPreferredScreenTimeoutMs(appContext, next);
                            if (fallbackCallback != null) {
                                fallbackCallback.onStateChanged();
                            }
                        } else {
                            notifyUser("修改息屏时长失败", true);
                        }
                        refreshDynamicState();
                    }
                });
        timeoutValueView = (TextView) timeoutCard.getTag();
        cards.addView(timeoutCard, cardMargins());

        // Card 6: Domestic Captive Portal toggle
        LinearLayout captiveCard = createActionCardWithValue(
                PsIconView.ICON_GLOBE,
                "联网校验",
                COLOR_ACCENT_GREEN,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (!PortalSystemHelper.hasWriteSecureSettings(appContext)) {
                            notifyUser("缺少 WRITE_SECURE_SETTINGS 授权，请先通过 ADB 初始化", true);
                            return;
                        }
                        boolean next = !PortalSystemHelper.isDomesticCaptivePortal(appContext);
                        if (PortalSystemHelper.setDomesticCaptivePortal(appContext, next)) {
                            if (fallbackCallback != null) {
                                fallbackCallback.onStateChanged();
                            }
                        } else {
                            notifyUser("切换联网校验失败", true);
                        }
                        refreshDynamicState();
                    }
                });
        captiveValueView = (TextView) captiveCard.getTag();
        cards.addView(captiveCard, cardMargins());

        // Card 7: Sleep / Lock screen
        View lockCard = createActionCard(PsIconView.ICON_POWER, "立即息屏", null, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!PortalHotkeyService.isServiceRunning()) {
                    notifyUser("无障碍服务未连接，请先通过 ADB 初始化启用立即息屏", true);
                    return;
                }
                dismissImmediate();
                mainHandler.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        PortalHotkeyService.lockScreen();
                    }
                }, 80L);
            }
        });
        cards.addView(lockCard, cardMargins());

        // Card 8: Native PS Portal UI (Android 13 stock) or Android System Settings (Android 15+)
        final boolean isAndroid15Plus = Build.VERSION.SDK_INT >= 35;
        View nativeCard = createActionCard(
                PsIconView.ICON_GEAR,
                isAndroid15Plus ? "系统设置" : "设定 / 原生界面",
                null,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        dismissImmediate();
                        if (isAndroid15Plus) {
                            try {
                                Intent intent = new Intent(Settings.ACTION_SETTINGS);
                                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                                appContext.startActivity(intent);
                            } catch (Exception e) {
                                Log.w(TAG, "Failed to open Android System Settings", e);
                            }
                        } else {
                            PortalSystemHelper.launchStockHome(appContext);
                        }
                    }
                });
        if (isAndroid15Plus) {
            LinearLayout.LayoutParams lastCardLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            cards.addView(nativeCard, lastCardLp);
        } else {
            cards.addView(nativeCard, cardMargins());

            // Card 9 (Bottom): Standalone Android Back button — hidden on Android 15+ (native gesture nav)
            View backCard = createActionCard(PsIconView.ICON_BACK, "系统返回键", null, new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    dispatchBackToUnderlyingApp();
                }
            });
            LinearLayout.LayoutParams lastCardLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            cards.addView(backCard, lastCardLp);
        }

        mainMenuScroll.addView(cards, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        contentHost.addView(mainMenuScroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Secondary page: App List Submenu (hidden until user clicks "应用列表 ›")
        appListPage = buildAppListSubmenuPage();
        appListPage.setVisibility(View.GONE);
        contentHost.addView(appListPage, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        panelView.addView(contentHost, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // Inline toast-free status pill for feedback over Qmaster/third-party apps
        panelNoticeView = new TextView(themedContext);
        panelNoticeView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        panelNoticeView.setTypeface(Typeface.DEFAULT_BOLD);
        panelNoticeView.setGravity(Gravity.CENTER);
        panelNoticeView.setPadding(dp(12), dp(7), dp(12), dp(7));
        panelNoticeView.setVisibility(View.GONE);
        LinearLayout.LayoutParams noticeLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        noticeLp.setMargins(dp(18), dp(4), dp(18), dp(4));
        panelView.addView(panelNoticeView, noticeLp);

        // 3. Subtle bottom hint
        bottomHintView = new TextView(themedContext);
        bottomHintView.setText("右滑或按 ○ 关闭  •  方向键左右调节滑块");
        bottomHintView.setTextColor(COLOR_TEXT_MUTED);
        bottomHintView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        bottomHintView.setGravity(Gravity.CENTER);
        bottomHintView.setPadding(dp(14), dp(6), dp(14), dp(10));
        panelView.addView(bottomHintView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        FrameLayout.LayoutParams panelLp = new FrameLayout.LayoutParams(
                dp(PANEL_WIDTH_DP), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END);
        root.addView(panelShell, panelLp);
        return root;
    }

    private LinearLayout createSliderCard(int iconType, final boolean isBrightness) {
        final LinearLayout card = new LinearLayout(themedContext);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(dp(16), dp(10), dp(16), dp(10));
        card.setMinimumHeight(dp(54));
        card.setFocusable(true);
        card.setFocusableInTouchMode(false);
        card.setDefaultFocusHighlightEnabled(false);
        card.setBackground(makeCardBg(false));
        card.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override
            public void onFocusChange(View v, boolean hasFocus) {
                v.setBackground(makeCardBg(hasFocus));
            }
        });

        PsIconView icon = new PsIconView(themedContext, iconType);
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(24), dp(24));
        iconLp.rightMargin = dp(14);
        card.addView(icon, iconLp);

        PsSliderView slider = new PsSliderView(themedContext, new PsSliderView.OnProgressChangedListener() {
            @Override
            public void onProgressChanged(float fraction) {
                if (isBrightness) {
                    if (!PortalSystemHelper.hasWriteSettings(appContext)) {
                        notifyPermissionThrottled("缺少 WRITE_SETTINGS 授权，暂无法调节系统亮度");
                        updateBrightnessUi(PortalSystemHelper.getScreenBrightness(appContext));
                        return;
                    }
                    int value = PortalSystemHelper.MIN_BRIGHTNESS
                            + Math.round(fraction * (255 - PortalSystemHelper.MIN_BRIGHTNESS));
                    PortalSystemHelper.setScreenBrightness(appContext, value);
                    updateBrightnessUi(value);
                } else {
                    int vol = Math.round(fraction * maxMusicVolume);
                    if (audioManager != null) {
                        try {
                            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, vol, 0);
                        } catch (Exception ignored) {
                        }
                    }
                    updateVolumeUi(vol);
                }
            }
        });
        LinearLayout.LayoutParams sliderLp = new LinearLayout.LayoutParams(0, dp(34), 1f);
        sliderLp.rightMargin = dp(8);
        card.addView(slider, sliderLp);

        TextView valView = new TextView(themedContext);
        valView.setTextColor(COLOR_TEXT_MUTED);
        valView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        valView.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        valView.setMinWidth(dp(36));
        card.addView(valView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        if (isBrightness) {
            brightnessSlider = slider;
            brightnessValueView = valView;
        } else {
            volumeIconView = icon;
            volumeSlider = slider;
            volumeValueView = valView;
        }
        return card;
    }

    private LinearLayout createActionCard(
            int iconType,
            String label,
            String trailingText,
            View.OnClickListener clickListener) {
        final LinearLayout card = new LinearLayout(themedContext);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(dp(16), dp(10), dp(16), dp(10));
        card.setMinimumHeight(dp(46));
        card.setFocusable(true);
        card.setFocusableInTouchMode(false);
        card.setDefaultFocusHighlightEnabled(false);
        card.setClickable(true);
        card.setBackground(makeCardBg(false));
        card.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override
            public void onFocusChange(View v, boolean hasFocus) {
                v.setBackground(makeCardBg(hasFocus));
            }
        });
        card.setOnClickListener(clickListener);

        PsIconView icon = new PsIconView(themedContext, iconType);
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(20), dp(20));
        iconLp.rightMargin = dp(13);
        card.addView(icon, iconLp);

        TextView title = new TextView(themedContext);
        title.setText(label);
        title.setTextColor(COLOR_TEXT_PRIMARY);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        card.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (trailingText != null) {
            TextView trailing = new TextView(themedContext);
            trailing.setText(trailingText);
            trailing.setTextColor(COLOR_TEXT_MUTED);
            trailing.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            card.addView(trailing);
        }
        return card;
    }

    private LinearLayout createActionCardWithValue(
            int iconType,
            String label,
            int valueColor,
            View.OnClickListener clickListener) {
        LinearLayout card = createActionCard(iconType, label, null, clickListener);
        TextView valueView = new TextView(themedContext);
        valueView.setTextColor(valueColor);
        valueView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        valueView.setTypeface(Typeface.DEFAULT_BOLD);
        card.addView(valueView);
        card.setTag(valueView);
        return card;
    }

    private LinearLayout buildAppListSubmenuPage() {
        LinearLayout page = new LinearLayout(themedContext);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(18), dp(2), dp(18), dp(4));

        LinearLayout backCard = createActionCardWithValue(
                PsIconView.ICON_BACK,
                "应用列表",
                COLOR_TEXT_MUTED,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        hideAppListSubmenu();
                    }
                });
        appListBackRow = backCard;
        appListHeaderCount = (TextView) backCard.getTag();
        appListHeaderCount.setText("返回");
        LinearLayout.LayoutParams headerLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        headerLp.bottomMargin = dp(8);
        page.addView(backCard, headerLp);

        ScrollView listScroll = new ScrollView(themedContext);
        listScroll.setVerticalScrollBarEnabled(false);
        listScroll.setFocusable(false);
        listScroll.setDefaultFocusHighlightEnabled(false);

        appListContainer = new LinearLayout(themedContext);
        appListContainer.setOrientation(LinearLayout.VERTICAL);
        listScroll.addView(appListContainer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        page.addView(listScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return page;
    }

    private void preloadAppsForSubmenu() {
        appLoaderExecutor.execute(new Runnable() {
            @Override
            public void run() {
                final List<PortalSystemHelper.AppEntry> apps = PortalSystemHelper.loadUserApps(appContext);
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        cachedApps = apps != null ? apps : Collections.<PortalSystemHelper.AppEntry>emptyList();
                        if (appListCountView != null) {
                            appListCountView.setText(cachedApps.isEmpty() ? "全部 ›" : (cachedApps.size() + " 个 ›"));
                        }
                        if (panelVisible && inAppListSubmenu) {
                            populateAppListCards(false);
                        }
                    }
                });
            }
        });
    }

    private void showAppListSubmenu() {
        if (appListPage == null || mainMenuScroll == null) {
            return;
        }
        inAppListSubmenu = true;
        populateAppListCards(true);
        mainMenuScroll.setVisibility(View.GONE);
        appListPage.setVisibility(View.VISIBLE);
        appListPage.setAlpha(0f);
        appListPage.setTranslationX(dp(44));
        appListPage.animate()
                .alpha(1f)
                .translationX(0f)
                .setDuration(170L)
                .setInterpolator(new DecelerateInterpolator(2.0f))
                .start();
        if (bottomHintView != null) {
            bottomHintView.setText("按 × 启动应用  •  按 ○ 返回快捷菜单");
        }
        preloadAppsForSubmenu();
    }

    private void hideAppListSubmenu() {
        if (!inAppListSubmenu || appListPage == null || mainMenuScroll == null) {
            return;
        }
        inAppListSubmenu = false;
        appListPage.setVisibility(View.GONE);
        mainMenuScroll.setVisibility(View.VISIBLE);
        if (bottomHintView != null) {
            bottomHintView.setText("右滑或按 ○ 关闭  •  方向键左右调节滑块");
        }
        if (appListEntryRow != null) {
            appListEntryRow.post(new Runnable() {
                @Override
                public void run() {
                    if (appListEntryRow != null) {
                        appListEntryRow.requestFocus();
                    }
                }
            });
        }
    }

    private void populateAppListCards(boolean requestFirstFocus) {
        if (appListContainer == null) {
            return;
        }
        appListContainer.removeAllViews();
        if (appListHeaderCount != null) {
            appListHeaderCount.setText(cachedApps.isEmpty() ? "加载中..." : (cachedApps.size() + " 个"));
        }
        if (cachedApps.isEmpty()) {
            TextView empty = new TextView(themedContext);
            empty.setText("正在加载已安装应用...");
            empty.setTextColor(COLOR_TEXT_MUTED);
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(dp(12), dp(28), dp(12), dp(28));
            appListContainer.addView(empty, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            if (requestFirstFocus && appListBackRow != null) {
                appListBackRow.requestFocus();
            }
            return;
        }

        View firstCard = null;
        for (int i = 0; i < cachedApps.size(); i++) {
            final PortalSystemHelper.AppEntry entry = cachedApps.get(i);
            View card = createAppLaunchCard(entry);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i < cachedApps.size() - 1) {
                lp.bottomMargin = dp(6);
            }
            appListContainer.addView(card, lp);
            if (firstCard == null) {
                firstCard = card;
            }
        }
        if (requestFirstFocus) {
            final View focusTarget = firstCard != null ? firstCard : appListBackRow;
            if (focusTarget != null) {
                focusTarget.post(new Runnable() {
                    @Override
                    public void run() {
                        if (panelVisible && inAppListSubmenu) {
                            focusTarget.requestFocus();
                        }
                    }
                });
            }
        }
    }

    private LinearLayout createAppLaunchCard(final PortalSystemHelper.AppEntry entry) {
        final LinearLayout card = new LinearLayout(themedContext);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(dp(14), dp(10), dp(14), dp(10));
        card.setMinimumHeight(dp(54));
        card.setBackground(makeCardBg(false));
        card.setFocusable(true);
        card.setClickable(true);
        card.setDefaultFocusHighlightEnabled(false);

        ImageView iconView = new ImageView(themedContext);
        iconView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iconView.setImageDrawable(entry.icon);
        iconView.setClipToOutline(true);
        iconView.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(8));
            }
        });
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(32), dp(32));
        iconLp.rightMargin = dp(12);
        card.addView(iconView, iconLp);

        TextView labelView = new TextView(themedContext);
        labelView.setText(entry.label);
        labelView.setTextColor(COLOR_TEXT_PRIMARY);
        labelView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        labelView.setSingleLine(true);
        labelView.setEllipsize(TextUtils.TruncateAt.END);
        card.addView(labelView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final TextView chevron = new TextView(themedContext);
        chevron.setText("›");
        chevron.setTextColor(COLOR_TEXT_MUTED);
        chevron.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f);
        card.addView(chevron);

        card.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override
            public void onFocusChange(View v, boolean hasFocus) {
                card.setBackground(makeCardBg(hasFocus));
                chevron.setTextColor(hasFocus ? COLOR_TEXT_PRIMARY : COLOR_TEXT_MUTED);
            }
        });
        card.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissImmediate();
                PortalSystemHelper.launchApp(appContext, entry);
            }
        });
        return card;
    }

    private void refreshDynamicState() {
        if (overlayRoot == null) {
            return;
        }
        if (clockView != null) {
            clockView.setText(clockFormat.format(new Date()));
        }
        if (wifiIconView != null) {
            wifiIconView.setConnected(PortalSystemHelper.isWifiConnected(appContext));
        }
        int batteryPct = PortalSystemHelper.getBatteryPercent(appContext);
        boolean charging = PortalSystemHelper.isBatteryCharging(appContext);
        if (batteryTextView != null) {
            batteryTextView.setText(batteryPct >= 0 ? (batteryPct + "%") : "--%");
        }
        if (batteryIconView != null) {
            batteryIconView.setBattery(batteryPct, charging);
        }

        int brightness = PortalSystemHelper.getScreenBrightness(appContext);
        updateBrightnessUi(brightness);

        int vol = 0;
        if (audioManager != null) {
            int max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            if (max > 0) {
                maxMusicVolume = max;
            }
            vol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
        }
        updateVolumeUi(vol);

        if (consoleRow != null) {
            boolean alreadyInConsole = embeddedHost != null
                    || appContext.getPackageName().equals(currentForegroundPackage);
            consoleRow.setVisibility(alreadyInConsole ? View.GONE : View.VISIBLE);
        }

        if (wifiNetValueView != null) {
            boolean wifiOn = PortalSystemHelper.isWifiConnected(appContext);
            wifiNetValueView.setText(wifiOn ? "已连接" : "未连接");
            wifiNetValueView.setTextColor(wifiOn ? COLOR_ACCENT_GREEN : COLOR_TEXT_MUTED);
        }
        if (wifiAdbValueView != null) {
            boolean wifiAdb = PortalSystemHelper.isWifiAdbEnabled(appContext);
            wifiAdbValueView.setText(wifiAdb ? "开" : "关");
            wifiAdbValueView.setTextColor(wifiAdb ? COLOR_ACCENT_GREEN : COLOR_TEXT_MUTED);
        }
        if (perfModeRow != null && perfModeValueView != null) {
            boolean perfSupported = PortalSystemHelper.isPerfModeSupported();
            perfModeRow.setVisibility(perfSupported ? View.VISIBLE : View.GONE);
            if (perfSupported) {
                if (PortalSystemHelper.isPerfModeSwitching()) {
                    perfModeValueView.setText("切换中...");
                    perfModeValueView.setTextColor(COLOR_ACCENT_BLUE);
                } else if (PortalSystemHelper.isPerfModeEnabled()) {
                    perfModeValueView.setText("性能最高频");
                    perfModeValueView.setTextColor(COLOR_ACCENT_GREEN);
                } else {
                    perfModeValueView.setText("均衡");
                    perfModeValueView.setTextColor(COLOR_TEXT_MUTED);
                }
            }
        }
        if (usbModeRow != null && usbModeValueView != null) {
            boolean supported = PortalSystemHelper.isUsbModeSwitchSupported();
            usbModeRow.setVisibility(supported ? View.VISIBLE : View.GONE);
            if (supported) {
                if (PortalSystemHelper.isUsbModeSwitching()) {
                    usbModeValueView.setText("切换中...");
                    usbModeValueView.setTextColor(COLOR_ACCENT_BLUE);
                } else if (PortalSystemHelper.isUsbDeviceModeEnabled()) {
                    boolean configured = PortalSystemHelper.isUsbDeviceConfigured();
                    usbModeValueView.setText(PortalSystemHelper.isQhenAndroid15()
                            ? (configured ? "USB-C 已连" : "USB-C")
                            : (configured ? "已连PC" : "有线ADB"));
                    usbModeValueView.setTextColor(COLOR_ACCENT_GREEN);
                } else {
                    usbModeValueView.setText("手柄");
                    usbModeValueView.setTextColor(COLOR_TEXT_MUTED);
                }
            }
        }
        if (timeoutValueView != null) {
            int timeoutMs = PortalSystemHelper.getScreenOffTimeoutMs(appContext);
            timeoutValueView.setText(PortalSystemHelper.formatTimeout(timeoutMs));
        }
        if (captiveValueView != null) {
            boolean domestic = PortalSystemHelper.isDomesticCaptivePortal(appContext);
            captiveValueView.setText(domestic ? "国内" : "默认");
            captiveValueView.setTextColor(domestic ? COLOR_ACCENT_GREEN : COLOR_TEXT_MUTED);
        }
    }

    private void stepBrightness(int direction) {
        if (!PortalSystemHelper.hasWriteSettings(appContext)) {
            notifyPermissionThrottled("缺少 WRITE_SETTINGS 授权，暂无法调节系统亮度");
            return;
        }
        int current = PortalSystemHelper.getScreenBrightness(appContext);
        int next = current + direction * 18;
        int applied = PortalSystemHelper.setScreenBrightness(appContext, next);
        updateBrightnessUi(applied);
    }

    private void stepVolume(int direction) {
        if (audioManager == null) {
            return;
        }
        int current = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
        int next = Math.max(0, Math.min(maxMusicVolume, current + direction));
        try {
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, next, 0);
        } catch (Exception ignored) {
        }
        updateVolumeUi(next);
    }

    private void updateBrightnessUi(int brightness) {
        float fraction = (brightness - PortalSystemHelper.MIN_BRIGHTNESS)
                / (float) (255 - PortalSystemHelper.MIN_BRIGHTNESS);
        fraction = Math.max(0f, Math.min(1f, fraction));
        if (brightnessSlider != null) {
            brightnessSlider.setProgress(fraction);
        }
        if (brightnessValueView != null) {
            brightnessValueView.setText(Math.round(fraction * 100f) + "%");
        }
    }

    private void updateVolumeUi(int volume) {
        float fraction = maxMusicVolume > 0 ? (volume / (float) maxMusicVolume) : 0f;
        fraction = Math.max(0f, Math.min(1f, fraction));
        if (volumeSlider != null) {
            volumeSlider.setProgress(fraction);
        }
        if (volumeValueView != null) {
            volumeValueView.setText(Math.round(fraction * 100f) + "%");
        }
        if (volumeIconView != null) {
            volumeIconView.setIconType(volume <= 0 ? PsIconView.ICON_VOLUME_MUTE : PsIconView.ICON_VOLUME);
        }
    }

    private LinearLayout.LayoutParams cardMargins() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(6);
        return lp;
    }

    private android.graphics.drawable.Drawable makeCardBg(boolean focused) {
        if (focused) {
            return LiquidGlassDrawable.card(COLOR_CARD_FOCUSED, COLOR_FOCUS_RING, dp(14), true);
        }
        return LiquidGlassDrawable.quietTile(COLOR_CARD_BG, dp(14));
    }

    private int dp(int value) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, appContext.getResources().getDisplayMetrics()));
    }

    private final class EdgeSwipeTouchListener implements View.OnTouchListener {
        private float downX;
        private float downY;
        private long downTimeMs;
        private float maxTravelPx;
        private boolean triggered;

        @Override
        public boolean onTouch(View v, MotionEvent event) {
            if (!edgeTriggerAllowed || panelVisible || edgeStripPassingThrough) {
                return false;
            }
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = event.getRawX();
                    downY = event.getRawY();
                    downTimeMs = event.getEventTime();
                    maxTravelPx = 0f;
                    triggered = false;
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    float dx = downX - event.getRawX();
                    float dy = Math.abs(event.getRawY() - downY);
                    float dist = (float) Math.hypot(dx, dy);
                    if (dist > maxTravelPx) {
                        maxTravelPx = dist;
                    }
                    if (!triggered && dx >= dp(32) && dx > dy * 1.25f) {
                        triggered = true;
                        showOnMainThread();
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP: {
                    boolean wasTriggered = triggered;
                    triggered = false;
                    if (!wasTriggered) {
                        float upX = event.getRawX();
                        float upY = event.getRawY();
                        long elapsed = Math.max(12L, event.getEventTime() - downTimeMs);
                        if (maxTravelPx < dp(18)) {
                            long tapDuration = elapsed >= 350L ? Math.min(elapsed, 600L) : 18L;
                            forwardGestureThroughEdgeStrip(upX, upY, upX, upY, tapDuration);
                        } else {
                            long strokeDuration = Math.min(Math.max(elapsed, 40L), 300L);
                            forwardGestureThroughEdgeStrip(downX, downY, upX, upY, strokeDuration);
                        }
                    }
                    return true;
                }
                case MotionEvent.ACTION_CANCEL:
                    triggered = false;
                    return true;
                default:
                    return false;
            }
        }
    }

    private final class PanelSwipeCloseTouchListener implements View.OnTouchListener {
        private float downX;
        private float downY;
        private boolean tracking;

        @Override
        public boolean onTouch(View v, MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = event.getRawX();
                    downY = event.getRawY();
                    tracking = true;
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (tracking) {
                        float dx = event.getRawX() - downX;
                        float dy = Math.abs(event.getRawY() - downY);
                        if (dx >= dp(52) && dx > dy * 1.4f) {
                            tracking = false;
                            dismissAnimated();
                        }
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    tracking = false;
                    return true;
                default:
                    return false;
            }
        }
    }

    /**
     * Sleek monochrome PS Portal style pill slider (white active fill + crisp circular thumb).
     */
    private static final class PsSliderView extends View {
        interface OnProgressChangedListener {
            void onProgressChanged(float fraction);
        }

        private final OnProgressChangedListener listener;
        private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint trackRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint thumbShadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint thumbSpecPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF trackRect = new RectF();
        private final RectF fillRect = new RectF();
        private float progress = 0.5f;

        PsSliderView(Context context, OnProgressChangedListener listener) {
            super(context);
            this.listener = listener;
            trackPaint.setColor(Color.parseColor("#24FFFFFF"));
            trackRimPaint.setStyle(Paint.Style.STROKE);
            trackRimPaint.setStrokeWidth(1.0f);
            trackRimPaint.setColor(Color.parseColor("#18FFFFFF"));
            fillPaint.setColor(Color.parseColor("#F2FFFFFF"));
            thumbShadowPaint.setColor(Color.parseColor("#44000000"));
            thumbPaint.setColor(Color.WHITE);
            thumbSpecPaint.setColor(Color.parseColor("#20FFFFFF"));
        }

        void setProgress(float fraction) {
            float clamped = Math.max(0f, Math.min(1f, fraction));
            if (Math.abs(progress - clamped) > 0.001f) {
                progress = clamped;
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float density = getResources().getDisplayMetrics().density;
            float thumbR = 7.8f * density;
            float trackH = 5.2f * density;
            float left = thumbR;
            float right = Math.max(left + 1f, getWidth() - thumbR);
            float cy = getHeight() * 0.5f;
            float top = cy - trackH * 0.5f;
            float bottom = cy + trackH * 0.5f;
            float radius = trackH * 0.5f;

            trackRect.set(left, top, right, bottom);
            canvas.drawRoundRect(trackRect, radius, radius, trackPaint);
            canvas.drawRoundRect(trackRect, radius, radius, trackRimPaint);

            float thumbX = left + (right - left) * progress;
            fillRect.set(left, top, thumbX, bottom);
            canvas.drawRoundRect(fillRect, radius, radius, fillPaint);

            canvas.drawCircle(thumbX, cy + 1.2f * density, thumbR + 0.6f * density, thumbShadowPaint);
            canvas.drawCircle(thumbX, cy, thumbR, thumbPaint);
            canvas.drawCircle(thumbX - thumbR * 0.25f, cy - thumbR * 0.25f, thumbR * 0.35f, thumbSpecPaint);
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE) {
                if (getParent() != null) {
                    getParent().requestDisallowInterceptTouchEvent(true);
                }
                float density = getResources().getDisplayMetrics().density;
                float thumbR = 7.5f * density;
                float left = thumbR;
                float right = Math.max(left + 1f, getWidth() - thumbR);
                float next = (event.getX() - left) / (right - left);
                next = Math.max(0f, Math.min(1f, next));
                progress = next;
                invalidate();
                if (listener != null) {
                    listener.onProgressChanged(progress);
                }
                return true;
            }
            return action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL;
        }
    }

    /**
     * Crisp vector Wi-Fi signal icon matching PS Portal status bar.
     */
    static final class WifiIconView extends View {
        private final Paint arcPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF oval = new RectF();
        private boolean connected = true;

        WifiIconView(Context context) {
            super(context);
            arcPaint.setStyle(Paint.Style.STROKE);
            arcPaint.setStrokeCap(Paint.Cap.ROUND);
            dotPaint.setStyle(Paint.Style.FILL);
        }

        void setConnected(boolean connected) {
            if (this.connected != connected) {
                this.connected = connected;
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            int color = connected ? COLOR_TEXT_PRIMARY : COLOR_TEXT_MUTED;
            arcPaint.setColor(color);
            dotPaint.setColor(color);
            float w = getWidth();
            float h = getHeight();
            float cx = w * 0.5f;
            float cy = h * 0.88f;
            float stroke = Math.max(1.5f, h * 0.13f);
            arcPaint.setStrokeWidth(stroke);

            float[] radii = { h * 0.78f, h * 0.52f, h * 0.28f };
            for (float r : radii) {
                oval.set(cx - r, cy - r, cx + r, cy + r);
                canvas.drawArc(oval, 225f, 90f, false, arcPaint);
            }
            canvas.drawCircle(cx, cy, stroke * 0.75f, dotPaint);
        }
    }

    /**
     * Crisp vector Battery icon matching PS Portal status bar.
     */
    static final class BatteryIconView extends View {
        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF body = new RectF();
        private final RectF cap = new RectF();
        private final RectF fill = new RectF();
        private int percent = 50;
        private boolean charging;

        BatteryIconView(Context context) {
            super(context);
            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setColor(COLOR_TEXT_PRIMARY);
            fillPaint.setStyle(Paint.Style.FILL);
        }

        void setBattery(int percent, boolean charging) {
            this.percent = Math.max(0, Math.min(100, percent));
            this.charging = charging;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth();
            float h = getHeight();
            float sw = Math.max(1.5f, h * 0.13f);
            strokePaint.setStrokeWidth(sw);

            float capW = Math.max(2f, w * 0.09f);
            float bodyRight = w - capW - sw * 0.8f;
            body.set(sw * 0.5f, sw * 0.5f, bodyRight, h - sw * 0.5f);
            float r = h * 0.2f;
            canvas.drawRoundRect(body, r, r, strokePaint);

            cap.set(bodyRight + sw * 0.4f, h * 0.28f, w, h * 0.72f);
            fillPaint.setColor(COLOR_TEXT_PRIMARY);
            canvas.drawRoundRect(cap, capW * 0.4f, capW * 0.4f, fillPaint);

            float inset = sw * 1.45f;
            float availW = Math.max(0f, (bodyRight - inset) - inset);
            float fillW = availW * (percent / 100f);
            if (fillW > 0.5f) {
                if (charging) {
                    fillPaint.setColor(COLOR_ACCENT_GREEN);
                } else if (percent <= 15) {
                    fillPaint.setColor(Color.parseColor("#F87171"));
                } else {
                    fillPaint.setColor(COLOR_TEXT_PRIMARY);
                }
                fill.set(inset, inset, inset + fillW, h - inset);
                canvas.drawRoundRect(fill, r * 0.45f, r * 0.45f, fillPaint);
            }
        }
    }

    /**
     * Zero-dependency vector icon renderer for Quick Menu cards (Sun, Volume, Gear, Clock, Globe, Grid, Power).
     */
    static final class PsIconView extends View {
        static final int ICON_SUN = 1;
        static final int ICON_VOLUME = 2;
        static final int ICON_VOLUME_MUTE = 3;
        static final int ICON_GEAR = 4;
        static final int ICON_BACK = 5;
        static final int ICON_CLOCK = 6;
        static final int ICON_GRID = 7;
        static final int ICON_POWER = 8;
        static final int ICON_SLIDERS = 9;
        static final int ICON_GLOBE = 10;
        static final int ICON_ADB = 11;
        static final int ICON_REFRESH = 12;
        static final int ICON_TRASH = 13;
        static final int ICON_SORT = 14;
        static final int ICON_PLUS = 15;
        static final int ICON_WIFI = 16;
        static final int ICON_LOCK = 17;
        static final int ICON_USB = 18;
        static final int ICON_TOUCHPAD = 19;
        static final int ICON_PERF = 20;

        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final RectF rect = new RectF();
        private int iconType;

        PsIconView(Context context, int iconType) {
            super(context);
            this.iconType = iconType;
            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setStrokeCap(Paint.Cap.ROUND);
            strokePaint.setStrokeJoin(Paint.Join.ROUND);
            strokePaint.setColor(COLOR_TEXT_PRIMARY);
            fillPaint.setStyle(Paint.Style.FILL);
            fillPaint.setColor(COLOR_TEXT_PRIMARY);
        }

        void setIconType(int iconType) {
            if (this.iconType != iconType) {
                this.iconType = iconType;
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float s = Math.min(getWidth(), getHeight());
            float cx = getWidth() * 0.5f;
            float cy = getHeight() * 0.5f;
            float sw = Math.max(1.8f, s * 0.085f);
            strokePaint.setStrokeWidth(sw);

            switch (iconType) {
                case ICON_SUN: {
                    float coreR = s * 0.21f;
                    canvas.drawCircle(cx, cy, coreR, strokePaint);
                    float r1 = s * 0.33f;
                    float r2 = s * 0.44f;
                    for (int i = 0; i < 8; i++) {
                        double a = i * Math.PI / 4.0;
                        float cos = (float) Math.cos(a);
                        float sin = (float) Math.sin(a);
                        canvas.drawLine(cx + cos * r1, cy + sin * r1, cx + cos * r2, cy + sin * r2, strokePaint);
                    }
                    break;
                }
                case ICON_VOLUME:
                case ICON_VOLUME_MUTE: {
                    path.reset();
                    path.moveTo(cx - s * 0.34f, cy - s * 0.12f);
                    path.lineTo(cx - s * 0.16f, cy - s * 0.12f);
                    path.lineTo(cx + s * 0.03f, cy - s * 0.28f);
                    path.lineTo(cx + s * 0.03f, cy + s * 0.28f);
                    path.lineTo(cx - s * 0.16f, cy + s * 0.12f);
                    path.lineTo(cx - s * 0.34f, cy + s * 0.12f);
                    path.close();
                    canvas.drawPath(path, fillPaint);

                    if (iconType == ICON_VOLUME) {
                        rect.set(cx - s * 0.06f, cy - s * 0.18f, cx + s * 0.22f, cy + s * 0.18f);
                        canvas.drawArc(rect, -48f, 96f, false, strokePaint);
                        rect.set(cx - s * 0.08f, cy - s * 0.30f, cx + s * 0.36f, cy + s * 0.30f);
                        canvas.drawArc(rect, -48f, 96f, false, strokePaint);
                    } else {
                        canvas.drawLine(cx + s * 0.14f, cy - s * 0.13f, cx + s * 0.36f, cy + s * 0.13f, strokePaint);
                        canvas.drawLine(cx + s * 0.36f, cy - s * 0.13f, cx + s * 0.14f, cy + s * 0.13f, strokePaint);
                    }
                    break;
                }
                case ICON_GEAR: {
                    float outerR = s * 0.30f;
                    float innerR = s * 0.13f;
                    canvas.drawCircle(cx, cy, outerR, strokePaint);
                    canvas.drawCircle(cx, cy, innerR, strokePaint);
                    float t1 = s * 0.31f;
                    float t2 = s * 0.43f;
                    strokePaint.setStrokeWidth(sw * 1.45f);
                    for (int i = 0; i < 8; i++) {
                        double a = i * Math.PI / 4.0;
                        float cos = (float) Math.cos(a);
                        float sin = (float) Math.sin(a);
                        canvas.drawLine(cx + cos * t1, cy + sin * t1, cx + cos * t2, cy + sin * t2, strokePaint);
                    }
                    break;
                }
                case ICON_BACK: {
                    float tipX = cx - s * 0.30f;
                    float tailX = cx + s * 0.30f;
                    float wingX = cx - s * 0.04f;
                    float wingDy = s * 0.24f;
                    canvas.drawLine(tailX, cy, tipX, cy, strokePaint);
                    canvas.drawLine(wingX, cy - wingDy, tipX, cy, strokePaint);
                    canvas.drawLine(wingX, cy + wingDy, tipX, cy, strokePaint);
                    break;
                }
                case ICON_CLOCK: {
                    canvas.drawCircle(cx, cy, s * 0.38f, strokePaint);
                    canvas.drawLine(cx, cy, cx, cy - s * 0.20f, strokePaint);
                    canvas.drawLine(cx, cy, cx + s * 0.17f, cy + s * 0.08f, strokePaint);
                    break;
                }
                case ICON_GLOBE: {
                    float r = s * 0.38f;
                    canvas.drawCircle(cx, cy, r, strokePaint);
                    canvas.drawLine(cx - r, cy, cx + r, cy, strokePaint);
                    rect.set(cx - r * 0.48f, cy - r, cx + r * 0.48f, cy + r);
                    canvas.drawOval(rect, strokePaint);
                    break;
                }
                case ICON_ADB: {
                    // Clean terminal >_ symbol for Wireless ADB
                    rect.set(cx - s * 0.38f, cy - s * 0.30f, cx + s * 0.38f, cy + s * 0.30f);
                    canvas.drawRoundRect(rect, s * 0.10f, s * 0.10f, strokePaint);
                    canvas.drawLine(cx - s * 0.20f, cy - s * 0.11f, cx - s * 0.06f, cy, strokePaint);
                    canvas.drawLine(cx - s * 0.20f, cy + s * 0.11f, cx - s * 0.06f, cy, strokePaint);
                    canvas.drawLine(cx + s * 0.03f, cy + s * 0.11f, cx + s * 0.21f, cy + s * 0.11f, strokePaint);
                    break;
                }
                case ICON_REFRESH: {
                    float r = s * 0.33f;
                    rect.set(cx - r, cy - r, cx + r, cy + r);
                    canvas.drawArc(rect, -35f, 295f, false, strokePaint);
                    float ax = cx + r * 0.82f;
                    float ay = cy - r * 0.57f;
                    canvas.drawLine(ax, ay, ax + s * 0.03f, ay - s * 0.19f, strokePaint);
                    canvas.drawLine(ax, ay, ax - s * 0.18f, ay - s * 0.02f, strokePaint);
                    break;
                }
                case ICON_TRASH: {
                    float topY = cy - s * 0.22f;
                    float botY = cy + s * 0.34f;
                    canvas.drawLine(cx - s * 0.32f, topY, cx + s * 0.32f, topY, strokePaint);
                    canvas.drawLine(cx - s * 0.13f, topY, cx - s * 0.10f, cy - s * 0.34f, strokePaint);
                    canvas.drawLine(cx - s * 0.10f, cy - s * 0.34f, cx + s * 0.10f, cy - s * 0.34f, strokePaint);
                    canvas.drawLine(cx + s * 0.10f, cy - s * 0.34f, cx + s * 0.13f, topY, strokePaint);
                    path.reset();
                    path.moveTo(cx - s * 0.24f, topY);
                    path.lineTo(cx - s * 0.20f, botY);
                    path.lineTo(cx + s * 0.20f, botY);
                    path.lineTo(cx + s * 0.24f, topY);
                    canvas.drawPath(path, strokePaint);
                    canvas.drawLine(cx - s * 0.08f, cy - s * 0.08f, cx - s * 0.07f, cy + s * 0.20f, strokePaint);
                    canvas.drawLine(cx + s * 0.08f, cy - s * 0.08f, cx + s * 0.07f, cy + s * 0.20f, strokePaint);
                    break;
                }
                case ICON_GRID: {
                    float cell = s * 0.28f;
                    float gap = s * 0.10f;
                    float startX = cx - cell - gap * 0.5f;
                    float startY = cy - cell - gap * 0.5f;
                    float rad = s * 0.07f;
                    for (int rIdx = 0; rIdx < 2; rIdx++) {
                        for (int cIdx = 0; cIdx < 2; cIdx++) {
                            float x = startX + cIdx * (cell + gap);
                            float y = startY + rIdx * (cell + gap);
                            rect.set(x, y, x + cell, y + cell);
                            canvas.drawRoundRect(rect, rad, rad, strokePaint);
                        }
                    }
                    break;
                }
                case ICON_POWER: {
                    float r = s * 0.34f;
                    rect.set(cx - r, cy - r, cx + r, cy + r);
                    canvas.drawArc(rect, -55f, 290f, false, strokePaint);
                    canvas.drawLine(cx, cy - s * 0.42f, cx, cy - s * 0.06f, strokePaint);
                    break;
                }
                case ICON_SLIDERS: {
                    // Matches PS Portal top-right Quick Menu sliders icon
                    float x1 = cx - s * 0.34f;
                    float x2 = cx + s * 0.34f;
                    float y1 = cy - s * 0.16f;
                    float y2 = cy + s * 0.16f;
                    float kr = s * 0.10f;
                    canvas.drawLine(x1, y1, x2, y1, strokePaint);
                    canvas.drawLine(x1, y2, x2, y2, strokePaint);
                    canvas.drawCircle(cx + s * 0.12f, y1, kr, fillPaint);
                    canvas.drawCircle(cx - s * 0.12f, y2, kr, fillPaint);
                    break;
                }
                case ICON_SORT: {
                    // Clean 3 staggered horizontal bars + small down arrow
                    float lx = cx - s * 0.36f;
                    canvas.drawLine(lx, cy - s * 0.24f, cx + s * 0.08f, cy - s * 0.24f, strokePaint);
                    canvas.drawLine(lx, cy, cx - s * 0.02f, cy, strokePaint);
                    canvas.drawLine(lx, cy + s * 0.24f, cx - s * 0.14f, cy + s * 0.24f, strokePaint);
                    float ax = cx + s * 0.24f;
                    float topY = cy - s * 0.24f;
                    float botY = cy + s * 0.26f;
                    canvas.drawLine(ax, topY, ax, botY, strokePaint);
                    canvas.drawLine(ax - s * 0.12f, botY - s * 0.13f, ax, botY, strokePaint);
                    canvas.drawLine(ax + s * 0.12f, botY - s * 0.13f, ax, botY, strokePaint);
                    break;
                }
                case ICON_PLUS: {
                    float arm = s * 0.30f;
                    canvas.drawLine(cx - arm, cy, cx + arm, cy, strokePaint);
                    canvas.drawLine(cx, cy - arm, cx, cy + arm, strokePaint);
                    break;
                }
                case ICON_WIFI: {
                    float baseY = cy + s * 0.28f;
                    float[] radii = { s * 0.44f, s * 0.29f, s * 0.15f };
                    for (float r : radii) {
                        rect.set(cx - r, baseY - r, cx + r, baseY + r);
                        canvas.drawArc(rect, 225f, 90f, false, strokePaint);
                    }
                    canvas.drawCircle(cx, baseY, sw * 0.65f, fillPaint);
                    break;
                }
                case ICON_LOCK: {
                    float bw = s * 0.56f;
                    float bh = s * 0.42f;
                    float top = cy - s * 0.04f;
                    rect.set(cx - bw * 0.5f, top, cx + bw * 0.5f, top + bh);
                    canvas.drawRoundRect(rect, s * 0.09f, s * 0.09f, strokePaint);
                    float sr = s * 0.18f;
                    rect.set(cx - sr, top - sr * 1.45f, cx + sr, top + sr * 0.55f);
                    canvas.drawArc(rect, 180f, 180f, false, strokePaint);
                    break;
                }
                case ICON_USB: {
                    // Clean monochrome USB trident icon matching PS Portal thin-stroke icon style
                    float topY = cy - s * 0.38f;
                    float botY = cy + s * 0.32f;
                    canvas.drawLine(cx, botY, cx, topY, strokePaint);
                    // Top arrowhead
                    canvas.drawLine(cx - s * 0.12f, topY + s * 0.13f, cx, topY, strokePaint);
                    canvas.drawLine(cx + s * 0.12f, topY + s * 0.13f, cx, topY, strokePaint);
                    // Bottom origin circle
                    canvas.drawCircle(cx, botY, s * 0.085f, fillPaint);
                    // Left branch ending in circle
                    float lx = cx - s * 0.25f;
                    float ly = cy - s * 0.07f;
                    path.reset();
                    path.moveTo(cx, cy + s * 0.12f);
                    path.lineTo(lx, cy + s * 0.02f);
                    path.lineTo(lx, ly);
                    canvas.drawPath(path, strokePaint);
                    canvas.drawCircle(lx, ly - s * 0.02f, s * 0.065f, fillPaint);
                    // Right branch ending in small square
                    float rx = cx + s * 0.25f;
                    float ry = cy - s * 0.13f;
                    path.reset();
                    path.moveTo(cx, cy + s * 0.04f);
                    path.lineTo(rx, cy - s * 0.05f);
                    path.lineTo(rx, ry);
                    canvas.drawPath(path, strokePaint);
                    float sq = s * 0.065f;
                    rect.set(rx - sq, ry - sq, rx + sq, ry + sq);
                    canvas.drawRoundRect(rect, sq * 0.3f, sq * 0.3f, fillPaint);
                    break;
                }
                case ICON_TOUCHPAD: {
                    // Clean monochrome DualSense touchpad icon (rounded rect + bottom split divider)
                    float pw = s * 0.42f;
                    float ph = s * 0.32f;
                    rect.set(cx - pw, cy - ph, cx + pw, cy + ph);
                    canvas.drawRoundRect(rect, s * 0.11f, s * 0.11f, strokePaint);
                    float divY = cy + ph * 0.36f;
                    canvas.drawLine(cx - pw, divY, cx + pw, divY, strokePaint);
                    canvas.drawLine(cx, divY, cx, cy + ph, strokePaint);
                    break;
                }
                case ICON_PERF: {
                    // Clean monochrome lightning bolt icon for Performance mode
                    path.reset();
                    path.moveTo(cx + s * 0.06f, cy - s * 0.40f);
                    path.lineTo(cx - s * 0.24f, cy + s * 0.04f);
                    path.lineTo(cx + s * 0.02f, cy + s * 0.04f);
                    path.lineTo(cx - s * 0.08f, cy + s * 0.40f);
                    path.lineTo(cx + s * 0.26f, cy - s * 0.06f);
                    path.lineTo(cx - s * 0.01f, cy - s * 0.06f);
                    path.close();
                    canvas.drawPath(path, strokePaint);
                    break;
                }
                default:
                    break;
            }
        }
    }
}
