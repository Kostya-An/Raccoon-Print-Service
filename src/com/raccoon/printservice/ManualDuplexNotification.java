package com.raccoon.printservice;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.util.Log;

/**
 * Posted between the two passes of manual duplex printing: the first pass
 * prints even pages, then this notification asks the user to flip the printed
 * stack and confirm before the odd pages are sent.
 *
 * <p>When the print service is in the foreground (an active print job), the
 * notification is also posted as a full-screen intent: if the phone screen is
 * off or the user left the print dialog, Android wakes the screen and shows
 * the confirmation dialog directly. If that cannot be done (permission
 * revoked or screen locked), we fall back to a plain heads-up notification.
 */
final class ManualDuplexNotification {

    static final String EXTRA_TOKEN = "com.raccoon.printservice.extra.DUPLEX_TOKEN";
    static final String EXTRA_SHORT_EDGE = "com.raccoon.printservice.extra.DUPLEX_SHORT_EDGE";

    private static final String TAG = "RaccoonDuplex";
    private static final String CHANNEL_ID = "raccoon_manual_duplex";
    private static final int NOTIFICATION_ID_BASE = 0x7A000000;

    private ManualDuplexNotification() {
    }

    static void show(Context context, String token, boolean shortEdge) {
        Context app = context.getApplicationContext();
        NotificationManager manager =
                (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager == null || token == null) {
            return;
        }
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel channel = new NotificationChannel(CHANNEL_ID,
                    "Ручная двусторонняя печать", NotificationManager.IMPORTANCE_HIGH);
            channel.setDescription("Подсказки перевернуть листы между двумя проходами печати");
            channel.setBypassDnd(false);
            manager.createNotificationChannel(channel);
        }

        String flipAction = shortEdge
                ? "переверните стопку листов по короткому краю (как блокнот)"
                : "переверните стопку листов по длинному краю (как страницу книги)";
        String text = "Чётные страницы напечатаны. " + capitalize(flipAction)
                + ", вставьте её обратно в лоток и нажмите «Продолжить».";
        String bigText = text + "\n\nПосле подтверждения Raccoon напечатает нечётные "
                + "страницы на обратной стороне листов.";

        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }

        Intent openIntent = new Intent(app, ManualDuplexActivity.class);
        openIntent.putExtra(EXTRA_TOKEN, token);
        openIntent.putExtra(EXTRA_SHORT_EDGE, shortEdge);
        openIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent contentIntent = PendingIntent.getActivity(app, token.hashCode(),
                openIntent, flags);

        Intent continueIntent = new Intent(app, ManualDuplexActionReceiver.class);
        continueIntent.setAction(ManualDuplexActionReceiver.ACTION_CONTINUE);
        continueIntent.putExtra(EXTRA_TOKEN, token);
        PendingIntent continuePending = PendingIntent.getBroadcast(app,
                token.hashCode() + 1, continueIntent, flags);

        Intent cancelIntent = new Intent(app, ManualDuplexActionReceiver.class);
        cancelIntent.setAction(ManualDuplexActionReceiver.ACTION_CANCEL);
        cancelIntent.putExtra(EXTRA_TOKEN, token);
        PendingIntent cancelPending = PendingIntent.getBroadcast(app,
                token.hashCode() + 2, cancelIntent, flags);

        Notification.Builder builder;
        if (Build.VERSION.SDK_INT >= 26) {
            builder = new Notification.Builder(app, CHANNEL_ID);
        } else {
            builder = new Notification.Builder(app);
        }
        builder.setSmallIcon(R.drawable.ic_stat_print)
                .setContentTitle("Двусторонняя печать: переверните листы")
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(bigText))
                .setContentIntent(contentIntent)
                .setOngoing(true)
                .setAutoCancel(false)
                .setOnlyAlertOnce(false)
                .setCategory(Notification.CATEGORY_CALL)
                .setPriority(Notification.PRIORITY_HIGH)
                .addAction(android.R.drawable.ic_media_play, "Продолжить", continuePending)
                .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Отмена", cancelPending);

        // Try to show it as a full-screen intent so the dialog wakes up even if
        // the user is away from the print dialog. Requires USE_FULL_SCREEN_INTENT
        // on API 34+; when it is not granted we keep the plain notification.
        if (Build.VERSION.SDK_INT >= 21 && Build.VERSION.SDK_INT < 34
                || Build.VERSION.SDK_INT >= 34 && app.checkSelfPermission(
                        android.Manifest.permission.USE_FULL_SCREEN_INTENT)
                        == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            try {
                builder.setFullScreenIntent(contentIntent, true);
            } catch (Exception ignored) {
                // Older platforms or OEM quirks: fall through to the plain
                // notification below.
            }
        }

        try {
            manager.notify(notificationId(token), builder.build());
            Log.i(TAG, "manual duplex notification posted for token " + token);
        } catch (SecurityException e) {
            Log.w(TAG, "cannot post manual duplex notification", e);
        }
    }

    static void cancel(Context context, String token) {
        if (context == null || token == null) {
            return;
        }
        NotificationManager manager = (NotificationManager) context.getApplicationContext()
                .getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager != null) {
            manager.cancel(notificationId(token));
        }
    }

    private static int notificationId(String token) {
        return NOTIFICATION_ID_BASE ^ (token == null ? 0 : token.hashCode());
    }

    private static String capitalize(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        return Character.toUpperCase(value.charAt(0)) + value.substring(1);
    }
}