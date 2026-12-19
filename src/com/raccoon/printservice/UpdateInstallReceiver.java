package com.raccoon.printservice;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.util.Log;
import android.widget.Toast;

/**
 * Receives install status broadcasts from PackageInstaller sessions created by
 * {@link UpdateInstaller}.
 */
public class UpdateInstallReceiver extends BroadcastReceiver {

    public static final String ACTION_INSTALL_STATUS =
            "com.raccoon.printservice.action.INSTALL_STATUS";
    private static final String TAG = "RaccoonInstall";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !ACTION_INSTALL_STATUS.equals(intent.getAction())) {
            return;
        }
        Context app = context.getApplicationContext();
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS,
                PackageInstaller.STATUS_FAILURE);
        String statusMessage = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);

        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirm = (Intent) intent.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirm != null) {
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                try {
                    app.startActivity(confirm);
                    return;
                } catch (Exception e) {
                    Log.w(TAG, "Cannot start installer confirmation", e);
                }
            }
            finish(app, false, "Не удалось открыть системное окно установки. "
                    + "Скачайте APK со страницы релизов GitHub и установите вручную.");
            return;
        }
        if (status == PackageInstaller.STATUS_SUCCESS) {
            finish(app, true, "Обновление установлено.");
            return;
        }
        finish(app, false, describeStatus(status, statusMessage));
    }

    private static void finish(Context app, boolean success, String message) {
        Log.i(TAG, (success ? "Install success: " : "Install failed: ") + message);
        UpdateInstaller.dispatchResult(success, message);
        try {
            Toast.makeText(app, message, Toast.LENGTH_LONG).show();
        } catch (Exception ignored) {
        }
    }

    private static String describeStatus(int status, String statusMessage) {
        if (status == PackageInstaller.STATUS_FAILURE_ABORTED) {
            return "Установка обновления отменена.";
        }
        if (status == PackageInstaller.STATUS_FAILURE_CONFLICT) {
            return "Обновление не установлено: установленная версия подписана другим ключом. "
                    + "Удалите старую версию приложения и установите новую вручную.";
        }
        if (status == PackageInstaller.STATUS_FAILURE_STORAGE) {
            return "Обновление не установлено: недостаточно свободного места.";
        }
        if (status == PackageInstaller.STATUS_FAILURE_INCOMPATIBLE) {
            return "Обновление не установлено: версия несовместима с этим устройством.";
        }
        if (status == PackageInstaller.STATUS_FAILURE_INVALID) {
            return "Обновление не установлено: файл APK повреждён или недействителен.";
        }
        if (status == PackageInstaller.STATUS_FAILURE_BLOCKED) {
            return "Обновление не установлено: установка заблокирована системой или "
                    + "администратором устройства.";
        }
        String detail = statusMessage == null ? "" : statusMessage.trim();
        if (detail.isEmpty()) {
            return "Не удалось установить обновление (код " + status + ").";
        }
        return "Не удалось установить обновление: " + detail;
    }
}
