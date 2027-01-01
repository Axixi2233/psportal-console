package cn.axi.psportal;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.Context;
import android.content.Intent;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Build;
import android.util.Log;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Coordinates Android 13+ Wireless Debugging pairing via NSD (_adb-tls-pairing._tcp.)
 * and a RemoteInput notification so users can enter the 6-digit code directly from the
 * notification shade without leaving Android's "Pair device with pairing code" dialog.
 */
final class AdbPairingNotificationHelper {
    private static final String TAG = "PortalConsole";

    static final String CHANNEL_ID = "portal_adb_pairing";
    static final int NOTIFICATION_ID = 41001;
    static final String ACTION_PAIR_REPLY = "cn.axi.psportal.ACTION_ADB_PAIR_REPLY";
    static final String ACTION_PAIR_CANCEL = "cn.axi.psportal.ACTION_ADB_PAIR_CANCEL";
    static final String ACTION_PAIRING_RESULT = "cn.axi.psportal.ACTION_ADB_PAIRING_RESULT";
    static final String KEY_PAIRING_INPUT = "pairing_input";
    static final String EXTRA_SUCCESS = "success";
    static final String EXTRA_MESSAGE = "message";
    static final String EXTRA_PORT = "port";

    private static final String PAIRING_SERVICE_TYPE = "_adb-tls-pairing._tcp.";

    interface PairingPortListener {
        void onPairingPortChanged(int port);
    }

    private static final ExecutorService PAIR_EXECUTOR = Executors.newSingleThreadExecutor();
    private static NsdManager nsdManager;
    private static NsdManager.DiscoveryListener discoveryListener;
    private static volatile int discoveredPairingPort = -1;
    private static volatile PairingPortListener portListener;

    private AdbPairingNotificationHelper() {
    }

    static int getDiscoveredPairingPort() {
        return discoveredPairingPort;
    }

    static void setPortListener(PairingPortListener listener) {
        portListener = listener;
    }

    static synchronized void startPairingDiscovery(final Context context, final boolean postNotification) {
        final Context appCtx = context.getApplicationContext();
        stopPairingDiscoveryInternal();
        discoveredPairingPort = -1;

        try {
            nsdManager = (NsdManager) appCtx.getSystemService(Context.NSD_SERVICE);
            if (nsdManager != null) {
                discoveryListener = new NsdManager.DiscoveryListener() {
                    @Override
                    public void onDiscoveryStarted(String regType) {
                    }

                    @Override
                    public void onServiceFound(NsdServiceInfo service) {
                        if (nsdManager == null) {
                            return;
                        }
                        try {
                            nsdManager.resolveService(service, new NsdManager.ResolveListener() {
                                @Override
                                public void onResolveFailed(NsdServiceInfo serviceInfo, int errorCode) {
                                }

                                @Override
                                public void onServiceResolved(NsdServiceInfo serviceInfo) {
                                    int port = serviceInfo.getPort();
                                    InetAddress host = serviceInfo.getHost();
                                    if (port <= 0) {
                                        return;
                                    }
                                    if (host != null && !(host instanceof Inet4Address) && discoveredPairingPort > 0) {
                                        return;
                                    }
                                    discoveredPairingPort = port;
                                    Log.i(TAG, "Discovered ADB pairing service on port " + port);
                                    PairingPortListener listener = portListener;
                                    if (listener != null) {
                                        listener.onPairingPortChanged(port);
                                    }
                                    if (postNotification) {
                                        showPairingNotification(appCtx, port, null);
                                    }
                                }
                            });
                        } catch (Exception e) {
                            Log.d(TAG, "Resolve pairing service skipped: " + e.getMessage());
                        }
                    }

                    @Override
                    public void onServiceLost(NsdServiceInfo service) {
                    }

                    @Override
                    public void onDiscoveryStopped(String serviceType) {
                    }

                    @Override
                    public void onStartDiscoveryFailed(String serviceType, int errorCode) {
                        stopPairingDiscoveryInternal();
                    }

                    @Override
                    public void onStopDiscoveryFailed(String serviceType, int errorCode) {
                    }
                };
                nsdManager.discoverServices(PAIRING_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discoveryListener);
            }
        } catch (Exception e) {
            Log.w(TAG, "Failed to start ADB pairing NSD discovery", e);
        }

        if (postNotification) {
            showPairingNotification(appCtx, discoveredPairingPort, null);
        }
    }

    static synchronized void stopPairingDiscovery(Context context, boolean cancelNotification) {
        stopPairingDiscoveryInternal();
        if (cancelNotification && context != null) {
            NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.cancel(NOTIFICATION_ID);
            }
        }
    }

    private static void stopPairingDiscoveryInternal() {
        if (nsdManager != null && discoveryListener != null) {
            try {
                nsdManager.stopServiceDiscovery(discoveryListener);
            } catch (Exception ignored) {
            }
        }
        discoveryListener = null;
    }

    static void showPairingNotification(Context context, int port, String errorHint) {
        NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) {
            return;
        }
        ensureChannel(nm);

        String title;
        String text;
        String inputHint;
        if (errorHint != null && !errorHint.isEmpty()) {
            title = "无线调试配对未完成";
            text = errorHint;
            inputHint = port > 0 ? ("重新输入 6 位配对码 (端口 " + port + ")") : "输入 端口:配对码 或 6位配对码";
        } else if (port > 0) {
            title = "已发现无线调试配对端口 " + port;
            text = "点击下方「输入配对码」，填入 6 位数字即可完成配对";
            inputHint = "输入 6 位配对码";
        } else {
            title = "等待系统「使用配对码配对」弹窗";
            text = "打开系统无线调试配对码后将自动识别端口；也可直接输入「端口 配对码」";
            inputHint = "6位配对码 或 端口:配对码";
        }

        RemoteInput remoteInput = new RemoteInput.Builder(KEY_PAIRING_INPUT)
                .setLabel(inputHint)
                .build();

        Intent replyIntent = new Intent(context, AdbPairingReceiver.class);
        replyIntent.setAction(ACTION_PAIR_REPLY);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            flags |= PendingIntent.FLAG_MUTABLE;
        }
        PendingIntent replyPi = PendingIntent.getBroadcast(context, 1, replyIntent, flags);

        Notification.Action replyAction = new Notification.Action.Builder(
                android.R.drawable.ic_menu_send, "输入配对码", replyPi)
                .addRemoteInput(remoteInput)
                .build();

        Intent cancelIntent = new Intent(context, AdbPairingReceiver.class);
        cancelIntent.setAction(ACTION_PAIR_CANCEL);
        int cancelFlags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            cancelFlags |= PendingIntent.FLAG_IMMUTABLE;
        }
        PendingIntent cancelPi = PendingIntent.getBroadcast(context, 2, cancelIntent, cancelFlags);
        Notification.Action cancelAction = new Notification.Action.Builder(
                android.R.drawable.ic_menu_close_clear_cancel, "关闭", cancelPi)
                .build();

        Notification notif = new Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .addAction(replyAction)
                .addAction(cancelAction)
                .build();

        nm.notify(NOTIFICATION_ID, notif);
    }

    static void showPairingProgressNotification(Context context, int port) {
        NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) {
            return;
        }
        ensureChannel(nm);
        Notification notif = new Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle("正在配对无线调试...")
                .setContentText("连接本机端口 " + port + " 并交换密钥")
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setProgress(0, 0, true)
                .build();
        nm.notify(NOTIFICATION_ID, notif);
    }

    static void showPairingSuccessNotification(Context context) {
        NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) {
            return;
        }
        ensureChannel(nm);
        Intent openIntent = new Intent(context, PortalLauncherActivity.class);
        openIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        PendingIntent openPi = PendingIntent.getActivity(context, 3, openIntent, flags);

        Notification notif = new Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle("无线调试配对成功")
                .setContentText("Portal 控制台已获得本机无线 ADB 授权，点击返回控制台")
                .setAutoCancel(true)
                .setContentIntent(openPi)
                .build();
        nm.notify(NOTIFICATION_ID, notif);
    }

    static void runPairingAsync(final Context context, final int port, final String code, final boolean fromNotification) {
        final Context appCtx = context.getApplicationContext();
        PAIR_EXECUTOR.execute(new Runnable() {
            @Override
            public void run() {
                AdbPairingClient.PairingResult res = AdbPairingClient.pair(appCtx, port, code);
                if (res.ok) {
                    stopPairingDiscovery(appCtx, false);
                    if (fromNotification) {
                        showPairingSuccessNotification(appCtx);
                    }
                } else if (fromNotification) {
                    showPairingNotification(appCtx, discoveredPairingPort > 0 ? discoveredPairingPort : port, res.message);
                }

                Intent broadcast = new Intent(ACTION_PAIRING_RESULT);
                broadcast.setPackage(appCtx.getPackageName());
                broadcast.putExtra(EXTRA_SUCCESS, res.ok);
                broadcast.putExtra(EXTRA_MESSAGE, res.message);
                broadcast.putExtra(EXTRA_PORT, port);
                appCtx.sendBroadcast(broadcast);
            }
        });
    }

    private static void ensureChannel(NotificationManager nm) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel existing = nm.getNotificationChannel(CHANNEL_ID);
            if (existing == null) {
                NotificationChannel ch = new NotificationChannel(
                        CHANNEL_ID, "无线调试配对", NotificationManager.IMPORTANCE_HIGH);
                ch.setDescription("用于在系统无线调试界面下拉直接输入 6 位配对码");
                nm.createNotificationChannel(ch);
            }
        }
    }
}
