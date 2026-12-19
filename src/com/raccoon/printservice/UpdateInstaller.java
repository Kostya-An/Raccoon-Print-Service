package com.raccoon.printservice;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.os.Build;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.ref.WeakReference;

/**
 * Installs a downloaded update APK through PackageInstaller sessions (API 21+).
 * Android always shows its own confirmation dialog before installing.
 */
public final class UpdateInstaller {

    public interface Listener {
        void onInstallResult(boolean success, String message);
    }

    private static final String APK_ENTRY = "base.apk";
    private static final int API_ANDROID_12 = 31;
    /**
     * {@code PendingIntent.FLAG_MUTABLE} (added in API 31). The constant is not
     * available in compileSdk 30, and the installer needs to fill in extras.
     */
    private static final int PENDING_INTENT_FLAG_MUTABLE = 0x02000000;

    private static WeakReference<Listener> activeListener;

    private UpdateInstaller() {
    }

    public static void setListener(Listener listener) {
        activeListener = listener == null ? null : new WeakReference<Listener>(listener);
    }

    /**
     * Delivers an installation result to the active listener.
     *
     * @return true when a live listener handled the result
     */
    static boolean dispatchResult(boolean success, String message) {
        Listener listener = activeListener == null ? null : activeListener.get();
        if (listener == null) {
            return false;
        }
        listener.onInstallResult(success, message);
        return true;
    }

    /**
     * Writes the APK into a fresh PackageInstaller session and commits it.
     * Blocking: call from a background thread. The final result arrives through
     * {@link UpdateInstallReceiver}.
     */
    public static void install(Context context, File apk) throws IOException {
        if (apk == null || !apk.isFile()) {
            throw new IOException("файл обновления не найден");
        }
        Context app = context.getApplicationContext();
        PackageInstaller installer = app.getPackageManager().getPackageInstaller();
        if (installer == null) {
            throw new IOException("системный установщик приложений недоступен");
        }

        // Drop stale sessions left over from previous failed/cancelled attempts.
        try {
            for (PackageInstaller.SessionInfo info : installer.getAllSessions()) {
                try {
                    installer.abandonSession(info.getSessionId());
                } catch (Exception ignored) {
                }
            }
        } catch (Exception ignored) {
        }

        PackageInstaller.SessionParams params =
                new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setSize(apk.length());
        int sessionId = installer.createSession(params);
        PackageInstaller.Session session = null;
        try {
            session = installer.openSession(sessionId);
            try (InputStream in = new FileInputStream(apk);
                 OutputStream out = session.openWrite(APK_ENTRY, 0L, apk.length())) {
                byte[] buffer = new byte[64 * 1024];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    out.write(buffer, 0, read);
                }
                session.fsync(out);
            }
            PendingIntent statusIntent = createStatusIntent(app, sessionId);
            session.commit(statusIntent.getIntentSender());
        } catch (Exception e) {
            if (session != null) {
                try {
                    session.abandon();
                } catch (Exception ignored) {
                }
            } else {
                try {
                    installer.abandonSession(sessionId);
                } catch (Exception ignored) {
                }
            }
            if (e instanceof IOException) {
                throw (IOException) e;
            }
            throw new IOException(describe(e));
        } finally {
            if (session != null) {
                try {
                    session.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private static PendingIntent createStatusIntent(Context app, int sessionId) {
        Intent intent = new Intent(app, UpdateInstallReceiver.class);
        intent.setAction(UpdateInstallReceiver.ACTION_INSTALL_STATUS);
        intent.putExtra(PackageInstaller.EXTRA_SESSION_ID, sessionId);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= API_ANDROID_12) {
            flags |= PENDING_INTENT_FLAG_MUTABLE;
        }
        return PendingIntent.getBroadcast(app, sessionId, intent, flags);
    }

    private static String describe(Exception e) {
        String message = e.getMessage();
        if (message == null || message.trim().isEmpty()) {
            return e.getClass().getSimpleName();
        }
        return message.trim();
    }
}
