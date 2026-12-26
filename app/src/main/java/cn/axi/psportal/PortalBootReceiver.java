package cn.axi.psportal;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

/**
 * Restores PortalHotkeyService accessibility binding, preferred screen timeout,
 * and wireless ADB after reboot (PS Portal stock services reset accessibility and
 * screen_off_timeout during early boot).
 */
public final class PortalBootReceiver extends BroadcastReceiver {
    private static final String TAG = "PortalConsole";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) {
            return;
        }
        String action = intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !Intent.ACTION_LOCKED_BOOT_COMPLETED.equals(action)) {
            return;
        }

        final Context appCtx = context.getApplicationContext();
        Log.i(TAG, "PortalBootReceiver triggered: " + action);

        final PendingResult pendingResult = goAsync();
        final Handler handler = new Handler(Looper.getMainLooper());

        // Immediate attempt + delayed retries after Sony boot services finish initializing
        PortalSystemHelper.restoreBootState(appCtx, "boot_immediate");

        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                PortalSystemHelper.restoreBootState(appCtx, "boot_5s");
            }
        }, 5000L);

        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                PortalSystemHelper.restoreBootState(appCtx, "boot_15s");
                pendingResult.finish();
            }
        }, 15000L);
    }
}
