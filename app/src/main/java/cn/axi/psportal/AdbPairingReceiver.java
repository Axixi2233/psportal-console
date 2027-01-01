package cn.axi.psportal;

import android.app.RemoteInput;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;

/**
 * Handles RemoteInput pairing-code submissions and cancel actions from the pairing notification.
 */
public final class AdbPairingReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || intent.getAction() == null) {
            return;
        }
        String action = intent.getAction();
        if (AdbPairingNotificationHelper.ACTION_PAIR_CANCEL.equals(action)) {
            AdbPairingNotificationHelper.stopPairingDiscovery(context, true);
            return;
        }
        if (!AdbPairingNotificationHelper.ACTION_PAIR_REPLY.equals(action)) {
            return;
        }

        Bundle results = RemoteInput.getResultsFromIntent(intent);
        CharSequence rawSeq = results != null
                ? results.getCharSequence(AdbPairingNotificationHelper.KEY_PAIRING_INPUT)
                : null;
        String raw = rawSeq == null ? "" : rawSeq.toString().trim();
        if (raw.isEmpty()) {
            AdbPairingNotificationHelper.showPairingNotification(
                    context, AdbPairingNotificationHelper.getDiscoveredPairingPort(), "请输入 6 位配对码");
            return;
        }

        int port = AdbPairingNotificationHelper.getDiscoveredPairingPort();
        String code = raw;

        // Allow "39123 123456" or "39123:123456" when user specifies port manually
        String[] tokens = raw.split("[:\\s]+");
        if (tokens.length >= 2) {
            try {
                int parsedPort = Integer.parseInt(tokens[0].trim());
                if (parsedPort > 0 && parsedPort <= 65535) {
                    port = parsedPort;
                    code = tokens[1].trim();
                }
            } catch (NumberFormatException ignored) {
            }
        }

        if (port <= 0) {
            AdbPairingNotificationHelper.showPairingNotification(
                    context, -1, "尚未检测到系统配对端口，请先打开「使用配对码配对」或输入「端口:配对码」");
            return;
        }

        AdbPairingNotificationHelper.showPairingProgressNotification(context, port);
        AdbPairingNotificationHelper.runPairingAsync(context, port, code, true);
    }
}
