package com.raccoon.printservice;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.format.Formatter;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

/**
 * Launcher / settings / diagnostics screen for Raccoon Print Service.
 * No AndroidX dependencies and no lambdas on purpose, so the APK can be built
 * with the bare SDK tools (aapt + javac + d8).
 */
public class SettingsActivity extends Activity {

    private static final String TAG = "RaccoonSettings";
    private static final int COLOR_STATUS_NORMAL = 0xFF334155;
    private static final int COLOR_STATUS_ERROR = 0xFFB91C1C;

    private Button scanButton;
    private Button addPrinterButton;
    private Button printOptionsButton;
    private Button checkUpdatesButton;
    private Button howToButton;
    private Button supportedButton;
    private TextView statusView;
    private TextView emptyView;
    private LinearLayout printerList;

    private ExecutorService executor;
    private ExecutorService updateExecutor;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private boolean busy;
    private AlertDialog updateDialog;
    private ProgressDialog downloadDialog;
    private boolean updateCheckRunning;
    private boolean updateDownloadRunning;
    private boolean installRunning;
    private boolean waitingInstallPermission;
    private File pendingInstallApk;

    private MdnsBrowser scanBrowser;
    private boolean scanActive;
    private boolean scanMdnsDone;
    private boolean scanLanDone;
    private final Map<String, PrinterEndpoint> scanFound = new LinkedHashMap<>();
    private final Runnable scanMdnsTimeout = new Runnable() {
        @Override
        public void run() {
            if (!scanActive) {
                return;
            }
            stopScanBrowser();
            scanMdnsDone = true;
            maybeFinishScan();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);

        scanButton = findViewById(R.id.btn_scan);
        addPrinterButton = findViewById(R.id.btn_add_printer);
        printOptionsButton = findViewById(R.id.btn_print_options);
        checkUpdatesButton = findViewById(R.id.btn_check_updates);
        howToButton = findViewById(R.id.btn_how_to);
        supportedButton = findViewById(R.id.btn_supported);
        statusView = findViewById(R.id.text_status);
        emptyView = findViewById(R.id.text_empty);
        printerList = findViewById(R.id.printer_list);

        executor = Executors.newSingleThreadExecutor(new ThreadFactory() {
            @Override
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, "RaccoonSettingsWorker");
                t.setDaemon(true);
                return t;
            }
        });
        updateExecutor = Executors.newSingleThreadExecutor(new ThreadFactory() {
            @Override
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, "RaccoonUpdateWorker");
                t.setDaemon(true);
                return t;
            }
        });
        UpdateInstaller.setListener(new UpdateInstaller.Listener() {
            @Override
            public void onInstallResult(boolean success, String message) {
                handleInstallResult(success, message);
            }
        });

        refreshPrinterList();

        maybeShowFirstRunPrintOptionsHint();

        scanButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startNetworkScan();
            }
        });
        addPrinterButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showAddPrinterDialog();
            }
        });
        printOptionsButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showPrintOptionsDialog();
            }
        });
        checkUpdatesButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                checkForUpdates(true);
            }
        });
        howToButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showHowToDialog();
            }
        });
        supportedButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showSupportedDialog();
            }
        });

        maybeAutoCheckUpdates();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshPrinterList();
        resumePendingInstallIfNeeded();
    }

    @Override
    protected void onDestroy() {
        UpdateInstaller.setListener(null);
        scanActive = false;
        mainHandler.removeCallbacks(scanMdnsTimeout);
        stopScanBrowser();
        if (updateDialog != null) {
            try {
                updateDialog.dismiss();
            } catch (Exception ignored) {
            }
            updateDialog = null;
        }
        dismissDownloadDialog();
        if (executor != null) {
            executor.shutdownNow();
        }
        if (updateExecutor != null) {
            updateExecutor.shutdownNow();
        }
        super.onDestroy();
    }

    private static final class PrinterForm {
        EditText host;
        EditText port;
        EditText path;
        EditText name;
    }

    private void showAddPrinterDialog() {
        if (busy) {
            return;
        }
        SharedPreferences prefs = Prefs.get(this);
        boolean exists = Prefs.isManualConfigured(prefs);
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_add_printer, null);
        final PrinterForm form = new PrinterForm();
        form.host = view.findViewById(R.id.edit_host);
        form.port = view.findViewById(R.id.edit_port);
        form.path = view.findViewById(R.id.edit_path);
        form.name = view.findViewById(R.id.edit_name);
        if (exists) {
            form.host.setText(Prefs.getHost(prefs));
            form.port.setText(String.valueOf(Prefs.getPort(prefs)));
            form.path.setText(Prefs.getPath(prefs));
            form.name.setText(Prefs.getName(prefs));
        } else {
            form.host.setText("");
            form.port.setText(String.valueOf(Prefs.DEFAULT_PORT));
            form.path.setText(Prefs.DEFAULT_PATH);
            form.name.setText("");
        }

        final AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(exists ? "Изменить принтер" : "Добавить принтер")
                .setView(view)
                .setPositiveButton("Сохранить", null)
                .setNegativeButton("Отмена", null)
                .create();
        dialog.setOnShowListener(new DialogInterface.OnShowListener() {
            @Override
            public void onShow(DialogInterface d) {
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(
                        new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                if (savePrinterForm(form, true)) {
                                    dialog.dismiss();
                                }
                            }
                        });
            }
        });
        dialog.show();
    }

    /** Validates the manual printer dialog, stores it in SharedPreferences and refreshes the list. */
    private boolean savePrinterForm(PrinterForm form, boolean announce) {
        String host = Prefs.normalizeHost(form.host.getText().toString());
        if (host.isEmpty()) {
            showFormError(form.host, "Укажите IP-адрес или имя принтера (например, 192.168.1.100).");
            return false;
        }

        String portText = form.port.getText().toString().trim();
        int port = Prefs.DEFAULT_PORT;
        if (!portText.isEmpty()) {
            try {
                port = Integer.parseInt(portText);
            } catch (NumberFormatException e) {
                port = -1;
            }
            if (port < 1 || port > 65535) {
                showFormError(form.port, "Порт должен быть числом от 1 до 65535 (у IPP обычно 631).");
                return false;
            }
        }

        String path = form.path.getText().toString().trim();
        if (path.isEmpty()) {
            path = Prefs.DEFAULT_PATH;
        }
        if (!path.startsWith("/")) {
            path = "/" + path;
        }

        String name = form.name.getText().toString().trim();
        if (name.isEmpty()) {
            name = Prefs.DEFAULT_NAME;
        }

        form.host.setText(host);
        form.port.setText(String.valueOf(port));
        form.path.setText(path);
        form.name.setText(name);

        Prefs.save(Prefs.get(this), host, port, path, name);

        if (announce) {
            showStatus("Принтер сохранён: «" + name + "».\n" + Prefs.authority(host, port) + path
                    + "\nОн появился в списке и в меню печати Android.", false);
        }
        refreshPrinterList();
        return true;
    }

    private void showFormError(EditText field, String message) {
        showStatus(message, true);
        try {
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
        } catch (Exception ignored) {
        }
        field.requestFocus();
    }

    private void showPrintOptionsDialog() {
        if (busy) {
            return;
        }
        final String[] items = {
                "Все страницы",
                "Только нечётные (1, 3, 5…)",
                "Только чётные (2, 4, 6…)"
        };
        int checked = Prefs.getPageParity(Prefs.get(this));
        new AlertDialog.Builder(this)
                .setTitle("Параметры печати")
                .setMessage("Какие страницы документа отправлять на печать. Фильтр применяется вместе "
                        + "с диапазоном, выбранным в системном диалоге печати Android.\n\n"
                        + "Для ручной двусторонней печати включите «Двусторонняя печать» в системном "
                        + "диалоге: на принтере без автодуплекса Raccoon сначала напечатает чётные "
                        + "страницы, попросит перевернуть листы и затем напечатает нечётные.")
                .setSingleChoiceItems(items, checked, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        Prefs.setPageParity(Prefs.get(SettingsActivity.this), which);
                        showStatus("Параметры печати сохранены: " + items[which] + ".", false);
                        dialog.dismiss();
                    }
                })
                .setNegativeButton("Закрыть", null)
                .show();
    }

    /**
     * First-launch hint: the system print dialog has no page-parity options, so
     * tell the user where to find them instead of leaving them searching for
     * the missing setting inside the Android dialog.
     */
    private void maybeShowFirstRunPrintOptionsHint() {
        SharedPreferences prefs = Prefs.get(this);
        if (Prefs.isPrintOptionsParityNotified(prefs)) {
            return;
        }
        Prefs.setPrintOptionsParityNotified(prefs);
        new AlertDialog.Builder(this)
                .setTitle("Где выбрать чётные / нечётные страницы?")
                .setMessage("В системном диалоге печати Android нет опций «чётные / нечётные "
                        + "страницы» — это ограничение самой Android.\n\n"
                        + "Raccoon добавляет их в «Параметрах печати» (кнопка ниже списка "
                        + "принтеров):\n• Все страницы (по умолчанию)\n• Только нечётные (1, 3, 5…)\n"
                        + "• Только чётные (2, 4, 6…)\n\n"
                        + "Этот диалог покажется один раз. Дальше опции можно поменять в любой "
                        + "момент кнопкой «Параметры печати».\n\n"
                        + "Ручная двусторонняя печать для принтеров без автодуплекса: выберите "
                        + "«Двусторонняя печать» в системном диалоге — Raccoon напечатает чётные "
                        + "страницы, попросит перевернуть стопку и напечатает нечётные.")
                .setPositiveButton("Параметры печати", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        showPrintOptionsDialog();
                    }
                })
                .setNegativeButton("Понятно", null)
                .show();
    }

    private void showHowToDialog() {
        new AlertDialog.Builder(this)
                .setTitle("Как включить")
                .setMessage("1.  Настройки Android → Подключённые устройства → Печать → "
                        + "Raccoon Print Service → включить.\n\n"
                        + "2.  В любом приложении: Поделиться или ⋮ → Печать → выберите нужный "
                        + "принтер из списка.\n\n"
                        + "3.  Принтеры в той же Wi-Fi/LAN сети находятся автоматически "
                        + "(mDNS/AirPrint/IPP Everywhere); ручной адрес можно указать кнопкой "
                        + "«Добавить принтер».\n\n"
                        + "Raccoon сам превращает документ в понятный принтеру формат: PDF (если "
                        + "принтер его принимает), Apple Raster (URF) или PWG Raster, и отправляет "
                        + "его по IPP.")
                .setPositiveButton("Открыть настройки печати", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        openSystemPrintSettings();
                    }
                })
                .setNegativeButton("Закрыть", null)
                .show();
    }

    private void showSupportedDialog() {
        new AlertDialog.Builder(this)
                .setTitle("Что поддерживается")
                .setMessage("•  Документы PDF (включая многостраничные) и изображения "
                        + "JPG / PNG / WebP / BMP.\n"
                        + "•  Автопоиск принтеров в Wi-Fi/LAN сети (mDNS/AirPrint) и сканирование "
                        + "подсети.\n"
                        + "•  Форматы печати: PDF напрямую, Apple Raster (URF) и PWG Raster "
                        + "(IPP Everywhere).\n"
                        + "•  Бумага, копии, цвет, двусторонняя печать, разрешение 300/600 dpi и "
                        + "диапазон страниц — если принтер это поддерживает.\n"
                        + "•  В «Параметрах печати» можно выбрать только чётные или только "
                        + "нечётные страницы.\n"
                        + "•  Ручная двусторонняя печать для принтеров без автодуплекса: Raccoon "
                        + "печатает чётные страницы, просит перевернуть листы в уведомлении и "
                        + "печатает нечётные.\n"
                        + "•  Цвет сохраняется при печати PDF и в цветном PWG Raster; URF печатает "
                        + "в оттенках серого.\n"
                        + "•  Автоматическая проверка обновлений раз в сутки.")
                .setPositiveButton("Понятно", null)
                .show();
    }

    // ---------------------------------------------------------------------
    // Connection check / test page
    // ---------------------------------------------------------------------

    private void checkPrinter(final PrinterEndpoint endpoint) {
        if (busy || endpoint == null || endpoint.host == null || endpoint.host.isEmpty()) {
            return;
        }
        final SharedPreferences prefs = Prefs.get(this);
        final String id = endpoint.id;
        final String host = endpoint.host;
        final int port = endpoint.port;
        final String path = endpoint.path;
        final String displayName = endpoint.name == null || endpoint.name.trim().isEmpty()
                ? host : endpoint.name.trim();
        startBusy("Проверка связи с «" + displayName + "» ("
                + Prefs.authority(host, port) + ")…");

        executor.execute(new Runnable() {
            @Override
            public void run() {
                IppClient.PrinterStatus st = IppClient.getPrinterStatus(host, port, path);
                PrinterEndpoint target = Prefs.findById(prefs, id);
                if (target == null) {
                    target = endpoint;
                }
                target.host = host;
                target.port = port;
                target.path = path;
                target.applyStatus(st);
                if (st.ok) {
                    Prefs.updatePrinter(prefs, target);
                }
                final boolean ok = st.ok;
                final String text;
                if (st.ok) {
                    StringBuilder sb = new StringBuilder("✓ Связь с принтером «"
                            + displayName + "» есть.");
                    if (!st.model.isEmpty()) {
                        sb.append("\nМодель: ").append(st.model);
                    }
                    sb.append("\nСостояние: ").append(st.stateText());
                    if (!st.stateMessage.isEmpty()) {
                        sb.append(" (").append(st.stateMessage).append(")");
                    }
                    if (st.queuedJobs >= 0) {
                        sb.append("\nЗаданий в очереди: ").append(st.queuedJobs);
                    }
                    sb.append("\nФормат печати: ").append(target.formatDescription());
                    sb.append("\n").append(target.describeCapabilities());
                    text = sb.toString();
                } else {
                    text = "✗ " + st.error;
                }
                postUi(new Runnable() {
                    @Override
                    public void run() {
                        endBusy();
                        showStatus(text, !ok);
                        refreshPrinterList();
                    }
                });
            }
        });
    }

    private void testPrinter(final PrinterEndpoint endpoint) {
        if (busy || endpoint == null || endpoint.host == null || endpoint.host.isEmpty()) {
            return;
        }
        final SharedPreferences prefs = Prefs.get(this);
        final String id = endpoint.id;
        final String host = endpoint.host;
        final int port = endpoint.port;
        final String path = endpoint.path;
        final String displayName = endpoint.name == null || endpoint.name.trim().isEmpty()
                ? host : endpoint.name.trim();
        startBusy("Проверяем принтер «" + displayName + "»…");

        executor.execute(new Runnable() {
            @Override
            public void run() {
                File testFile = null;
                File jpeg = null;
                try {
                    PrinterEndpoint target = Prefs.findById(prefs, id);
                    if (target == null) {
                        target = endpoint;
                    }
                    target.host = host;
                    target.port = port;
                    target.path = path;
                    IppClient.PrinterStatus st =
                            IppClient.getPrinterStatus(host, port, path, 5000, 8000);
                    if (st.ok) {
                        target.applyStatus(st);
                        Prefs.updatePrinter(prefs, target);
                    }
                    final String format = target.chooseFormat();
                    if (format == null) {
                        finishTestError("✗ Принтер не поддерживает PDF, Apple Raster (URF/W8) "
                                + "или PWG Raster.\nПоддерживаемые форматы: "
                                + target.describeSupportedFormats());
                        return;
                    }
                    final String formatDescription = target.formatDescription();
                    postUi(new Runnable() {
                        @Override
                        public void run() {
                            showStatus("Готовим тестовую страницу (" + formatDescription + ")…", false);
                        }
                    });

                    final PrinterEndpoint targetForPage = target;
                    Bitmap bitmap = buildTestPageBitmap(targetForPage);
                    String media = MediaProfiles.a4().keyword;
                    try {
                        String ext = PrinterEndpoint.FORMAT_PDF.equals(format) ? ".pdf"
                                : (PrinterEndpoint.FORMAT_PWG.equals(format) ? ".pwg" : ".urf");
                        testFile = new File(getCacheDir(), "raccoon_test_page" + ext);
                        if (PrinterEndpoint.FORMAT_PDF.equals(format)) {
                            jpeg = new File(getCacheDir(), "raccoon_test_page.jpg");
                            try (OutputStream jpgOut = new BufferedOutputStream(
                                    new FileOutputStream(jpeg), 1 << 16)) {
                                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 90, jpgOut)) {
                                    throw new IllegalStateException("Не удалось сжать тестовую страницу");
                                }
                            }
                            MediaProfiles.Profile a4 = MediaProfiles.a4();
                            PdfImageBuilder.writeImagePdf(jpeg, 2480, 3508,
                                    a4.widthPt, a4.heightPt, testFile);
                        } else {
                            int dpi = PrinterEndpoint.FORMAT_PWG.equals(format)
                                    ? target.pwgDpi() : target.urfDpi();
                            MediaProfiles.Profile a4 = MediaProfiles.a4();
                            try (OutputStream out = new BufferedOutputStream(
                                    new FileOutputStream(testFile), 1 << 16)) {
                                if (PrinterEndpoint.FORMAT_PWG.equals(format)) {
                                    PwgRasterEncoder.writeDocumentHeader(out);
                                    PwgRasterEncoder.writePage(out, bitmap, false,
                                            MediaProfiles.widthPx(a4, dpi),
                                            MediaProfiles.heightPx(a4, dpi),
                                            dpi, target.pwgType(), a4.keyword,
                                            a4.widthPt, a4.heightPt, 1);
                                } else {
                                    UrfEncoder.writeDocumentHeader(out, 1);
                                    UrfEncoder.writePage(out, bitmap, false,
                                            MediaProfiles.widthPx(a4, dpi),
                                            MediaProfiles.heightPx(a4, dpi), dpi);
                                }
                            }
                        }
                    } finally {
                        bitmap.recycle();
                        if (jpeg != null) {
                            //noinspection ResultOfMethodCallIgnored
                            jpeg.delete();
                        }
                    }

                    postUi(new Runnable() {
                        @Override
                        public void run() {
                            showStatus("Тестовая страница готова. Отправляем на "
                                    + Prefs.authority(host, port) + "…", false);
                        }
                    });

                    int dpiForIpp = PrinterEndpoint.FORMAT_PWG.equals(format)
                            ? target.pwgDpi() : target.urfDpi();
                    IppClient.Result result = IppClient.sendPrintJob(host, port, path, testFile,
                            format, media, "Raccoon Test Page", "Raccoon", 1, dpiForIpp);
                    final String text;
                    final boolean error;
                    if (result.ok) {
                        text = "✓ Тестовая страница отправлена (задание принтера №" + result.jobId
                                + ").\nФормат: " + target.formatDescription()
                                + "\nПринтер должен напечатать лист в течение примерно 30 секунд.";
                        error = false;
                    } else {
                        text = "✗ Не удалось напечатать: " + result.message;
                        error = true;
                    }
                    postUi(new Runnable() {
                        @Override
                        public void run() {
                            endBusy();
                            showStatus(text, error);
                            refreshPrinterList();
                        }
                    });
                } catch (OutOfMemoryError e) {
                    Log.w(TAG, "test page OOM", e);
                    finishTestError("✗ Недостаточно памяти для тестовой страницы.");
                } catch (Throwable t) {
                    Log.w(TAG, "test page failed", t);
                    String msg = t.getMessage();
                    finishTestError("✗ Не удалось подготовить тестовую страницу: "
                            + (msg == null || msg.trim().isEmpty() ? t.getClass().getSimpleName() : msg));
                } finally {
                    if (jpeg != null) {
                        //noinspection ResultOfMethodCallIgnored
                        jpeg.delete();
                    }
                    if (testFile != null) {
                        //noinspection ResultOfMethodCallIgnored
                        testFile.delete();
                    }
                }
            }
        });
    }

    private void finishTestError(final String text) {
        postUi(new Runnable() {
            @Override
            public void run() {
                endBusy();
                showStatus(text, true);
                refreshPrinterList();
            }
        });
    }

    // ---------------------------------------------------------------------
    // Network discovery from the settings screen
    // ---------------------------------------------------------------------

    private void startNetworkScan() {
        if (busy) {
            return;
        }
        busy = true;
        setButtonsEnabled(false);
        scanFound.clear();
        scanActive = true;
        scanMdnsDone = false;
        scanLanDone = false;
        showStatus("Поиск принтеров в сети (mDNS и LAN)…", false);

        stopScanBrowser();
        scanBrowser = new MdnsBrowser(this);
        scanBrowser.start(new MdnsBrowser.Listener() {
            @Override
            public void onPrinterService(final MdnsBrowser.MdnsService service) {
                postUi(new Runnable() {
                    @Override
                    public void run() {
                        if (!scanActive) {
                            return;
                        }
                        PrinterEndpoint ep = service.toEndpoint();
                        scanFound.put(ep.id, ep);
                        Prefs.upsertPrinter(Prefs.get(SettingsActivity.this), ep);
                        showStatus("Поиск… найдено: " + scanFound.size(), false);
                        refreshPrinterList();
                    }
                });
            }

            @Override
            public void onServiceLost(String serviceName) {
            }
        });
        mainHandler.removeCallbacks(scanMdnsTimeout);
        mainHandler.postDelayed(scanMdnsTimeout, 4500);

        executor.execute(new Runnable() {
            @Override
            public void run() {
                final List<PrinterEndpoint> lan = NetworkPrinterScanner.scan(SettingsActivity.this);
                postUi(new Runnable() {
                    @Override
                    public void run() {
                        if (!scanActive) {
                            return;
                        }
                        for (PrinterEndpoint ep : lan) {
                            scanFound.put(ep.id, ep);
                            Prefs.upsertPrinter(Prefs.get(SettingsActivity.this), ep);
                        }
                        scanLanDone = true;
                        if (scanMdnsDone) {
                            finishNetworkScan();
                        } else {
                            showStatus("Поиск… LAN готов, завершаем mDNS…", false);
                        }
                    }
                });
            }
        });
    }

    private void stopScanBrowser() {
        if (scanBrowser != null) {
            scanBrowser.stop();
            scanBrowser = null;
        }
    }

    private void maybeFinishScan() {
        if (scanActive && scanMdnsDone && scanLanDone) {
            finishNetworkScan();
        }
    }

    private void finishNetworkScan() {
        if (!scanActive) {
            return;
        }
        scanActive = false;
        mainHandler.removeCallbacks(scanMdnsTimeout);
        stopScanBrowser();
        endBusy();
        refreshPrinterList();
        if (scanFound.isEmpty()) {
            showStatus("Принтеры в сети не найдены.\nПроверьте, что телефон и принтер подключены "
                    + "к одной Wi-Fi сети, принтер включён и поддерживает IPP/AirPrint.", true);
            return;
        }
        StringBuilder sb = new StringBuilder("✓ Найдено принтеров: " + scanFound.size() + "\n");
        for (PrinterEndpoint ep : scanFound.values()) {
            sb.append("• ").append(ep.name);
            if (ep.model != null && !ep.model.trim().isEmpty()
                    && !ep.model.trim().equalsIgnoreCase(ep.name == null ? "" : ep.name.trim())) {
                sb.append(" (").append(ep.model.trim()).append(")");
            }
            sb.append(" — ").append(Prefs.authority(ep.host, ep.port)).append(ep.path).append("\n");
        }
        sb.append("Они появились в меню печати Android.");
        showStatus(sb.toString(), false);
    }

    /**
     * Rebuilds the printer list shown on the main screen: the manually added
     * printer (if configured) plus every printer discovered on the LAN. Each
     * row offers a connection check, a test page and edit/remove actions.
     */
    private void refreshPrinterList() {
        if (printerList == null || statusView == null) {
            return;
        }
        SharedPreferences prefs = Prefs.get(this);
        List<PrinterEndpoint> all = Prefs.getPrinters(prefs);
        printerList.removeAllViews();
        int shown = 0;
        for (final PrinterEndpoint ep : all) {
            if (ep == null || ep.host == null || ep.host.trim().isEmpty()) {
                continue;
            }
            final boolean manual = PrinterEndpoint.MANUAL_ID.equals(ep.id);
            if (manual && !Prefs.isManualConfigured(prefs)) {
                continue;
            }
            View row = LayoutInflater.from(this).inflate(R.layout.item_printer, printerList, false);
            TextView nameView = row.findViewById(R.id.item_name);
            TextView badgeView = row.findViewById(R.id.item_badge);
            TextView addressView = row.findViewById(R.id.item_address);
            TextView infoView = row.findViewById(R.id.item_info);
            Button checkButton = row.findViewById(R.id.btn_item_check);
            Button testButton = row.findViewById(R.id.btn_item_test);
            Button actionButton = row.findViewById(R.id.btn_item_action);

            String displayName = ep.name == null || ep.name.trim().isEmpty()
                    ? ep.host : ep.name.trim();
            nameView.setText(displayName);
            badgeView.setText(manual ? "вручную" : (ep.reachable ? "в сети" : "не в сети"));
            badgeView.setTextColor(manual ? 0xFF2563EB
                    : (ep.reachable ? 0xFF0F766E : 0xFFB91C1C));
            addressView.setText(Prefs.authority(ep.host, ep.port) + ep.path);

            StringBuilder info = new StringBuilder();
            if (ep.model != null && !ep.model.trim().isEmpty()
                    && !ep.model.trim().equalsIgnoreCase(displayName)) {
                info.append("Модель: ").append(ep.model.trim()).append("\n");
            }
            info.append("Формат: ").append(ep.formatDescription());
            info.append(" · ").append(ep.supportsColorOutput() ? "цвет" : "ч/б");
            info.append(" · ").append(ep.supportsDuplex()
                    ? "автодуплекс" : "ручной дуплекс");
            if (!manual && ep.source != null && !ep.source.trim().isEmpty()) {
                info.append("\nИсточник: ")
                        .append(PrinterEndpoint.SOURCE_SCAN.equals(ep.source)
                                ? "сканирование сети" : "mDNS/AirPrint");
            }
            infoView.setText(info.toString());

            checkButton.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    checkPrinter(ep);
                }
            });
            testButton.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    testPrinter(ep);
                }
            });
            if (manual) {
                actionButton.setText("Изменить");
                actionButton.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        showAddPrinterDialog();
                    }
                });
            } else {
                actionButton.setText("Удалить");
                actionButton.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        confirmRemovePrinter(ep);
                    }
                });
            }
            printerList.addView(row);
            shown++;
        }
        emptyView.setVisibility(shown == 0 ? View.VISIBLE : View.GONE);
        if (busy) {
            setViewTreeEnabled(printerList, false);
        }
    }

    private void confirmRemovePrinter(final PrinterEndpoint ep) {
        if (busy) {
            return;
        }
        String name = ep.name == null || ep.name.trim().isEmpty() ? ep.host : ep.name.trim();
        new AlertDialog.Builder(this)
                .setTitle("Удалить принтер?")
                .setMessage("«" + name + "» (" + Prefs.authority(ep.host, ep.port) + ep.path
                        + ") будет убран из списка и из меню печати Android. "
                        + "Найти его снова можно кнопкой «Найти принтеры».")
                .setPositiveButton("Удалить", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        Prefs.removePrinter(Prefs.get(SettingsActivity.this), ep.id);
                        showStatus("Принтер «" + name + "» удалён из списка.", false);
                        refreshPrinterList();
                    }
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    private static void setViewTreeEnabled(View view, boolean enabled) {
        if (view == null) {
            return;
        }
        view.setEnabled(enabled);
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                setViewTreeEnabled(group.getChildAt(i), enabled);
            }
        }
    }

    private void openSystemPrintSettings() {
        try {
            startActivity(new Intent("android.settings.PRINT_SETTINGS"));
        } catch (ActivityNotFoundException e) {
            showStatus("Системный экран настроек печати не найден.\nВключите сервис вручную: Настройки Android → Подключённые устройства → Печать → Raccoon Print Service.", true);
        } catch (Exception e) {
            showStatus("Не удалось открыть настройки печати: " + e.getMessage(), true);
        }
    }

    // ---------------------------------------------------------------------
    // Test page: A4 @ 300 dpi bitmap -> encoder chosen by the printer
    // ---------------------------------------------------------------------

    private static Bitmap buildTestPageBitmap(PrinterEndpoint endpoint) {
        final int width = 2480;
        final int height = 3508; // A4 at 300 dpi
        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bitmap);
        c.drawColor(Color.WHITE);
        c.scale(2f, 2f); // design grid 1240 x 1754 (150 dpi)

        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        // Header band
        p.setColor(0xFF0F766E);
        c.drawRect(0, 0, 1240, 300, p);

        // Little raccoon mask peeking from the header
        p.setColor(0xFF0B1220);
        c.drawCircle(1005, 150, 60, p);
        c.drawCircle(1135, 150, 60, p);
        c.drawRoundRect(new RectF(1005, 95, 1135, 205), 30, 30, p);
        p.setColor(Color.WHITE);
        c.drawCircle(1005, 150, 30, p);
        c.drawCircle(1135, 150, 30, p);
        p.setColor(0xFF0B1220);
        c.drawCircle(993, 152, 15, p);
        c.drawCircle(1123, 152, 15, p);

        // Titles
        p.setColor(Color.WHITE);
        p.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        p.setTextSize(60);
        c.drawText("Raccoon Print Service", 84, 146, p);
        p.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL));
        p.setTextSize(36);
        c.drawText("Тестовая печать с Android", 86, 218, p);

        // Main message
        p.setColor(0xFF0F172A);
        p.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        p.setTextSize(54);
        c.drawText("Если вы видите этот лист —", 90, 500, p);
        c.drawText("печать с Android работает.", 90, 578, p);

        p.setColor(0xFF0F766E);
        c.drawRect(90, 640, 1150, 649, p);

        // Details
        p.setColor(0xFF1E293B);
        p.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL));
        p.setTextSize(38);
        String date = new SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.ROOT).format(new Date());
        c.drawText("Принтер: " + endpoint.host + ":" + endpoint.port + endpoint.path, 90, 740, p);
        String format = endpoint.formatDescription();
        c.drawText("Формат: " + (format.length() > 42 ? format.substring(0, 42) : format)
                + ", ч/б", 90, 815, p);
        c.drawText("Бумага: A4, книжная, односторонняя", 90, 890, p);
        c.drawText("Дата: " + date, 90, 965, p);

        // Checklist box
        p.setColor(0xFFF0FDFA);
        c.drawRoundRect(new RectF(90, 1050, 1150, 1350), 30, 30, p);
        p.setColor(0xFFCCFBF1);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(3);
        c.drawRoundRect(new RectF(90, 1050, 1150, 1350), 30, 30, p);
        p.setStyle(Paint.Style.FILL);

        p.setColor(0xFF0F766E);
        p.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        p.setTextSize(36);
        c.drawText("Что проверить на этом листе:", 130, 1120, p);
        p.setColor(0xFF134E4A);
        p.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL));
        p.setTextSize(34);
        c.drawText("1. Текст чёткий, без полос и обрезанных краёв.", 130, 1190, p);
        c.drawText("2. Лист A4, ориентация книжная.", 130, 1252, p);
        c.drawText("3. Документ напечатан целиком, на одном листе.", 130, 1314, p);

        // Footer
        p.setColor(0xFF64748B);
        p.setTextSize(30);
        c.drawText("Raccoon Print Service 2.3  ·  IPP / PDF / URF / PWG Raster", 90, 1672, p);
        return bitmap;
    }

    // ---------------------------------------------------------------------
    // Self-update (GitHub Releases)
    // ---------------------------------------------------------------------

    private void maybeAutoCheckUpdates() {
        SharedPreferences prefs = Prefs.get(this);
        long now = System.currentTimeMillis();
        long last = Prefs.getLastUpdateCheck(prefs);
        if (last > 0 && now >= last && now - last < UpdateManager.CHECK_INTERVAL_MS) {
            return;
        }
        Prefs.setLastUpdateCheck(prefs, now);
        checkForUpdates(false);
    }

    private void checkForUpdates(final boolean manual) {
        if (updateCheckRunning) {
            if (manual) {
                showStatus("Проверка обновлений уже выполняется…", false);
            }
            return;
        }
        if (updateExecutor == null || updateExecutor.isShutdown()) {
            return;
        }
        updateCheckRunning = true;
        if (manual) {
            if (checkUpdatesButton != null) {
                checkUpdatesButton.setEnabled(false);
            }
            showStatus("Проверяем обновления на GitHub…", false);
        }
        Prefs.setLastUpdateCheck(Prefs.get(this), System.currentTimeMillis());
        final Context appContext = getApplicationContext();
        updateExecutor.execute(new Runnable() {
            @Override
            public void run() {
                final UpdateManager.CheckResult result = UpdateManager.checkForUpdate(appContext);
                postUi(new Runnable() {
                    @Override
                    public void run() {
                        updateCheckRunning = false;
                        if (checkUpdatesButton != null) {
                            checkUpdatesButton.setEnabled(true);
                        }
                        if (isFinishing() || isDestroyed()) {
                            return;
                        }
                        if (result.ok && result.update != null) {
                            showUpdateDialog(result);
                        } else if (manual) {
                            if (result.ok) {
                                showStatus("Установлена последняя версия ("
                                        + result.currentVersion + ").", false);
                            } else {
                                showStatus("Не удалось проверить обновления: "
                                        + result.message, true);
                            }
                        }
                    }
                });
            }
        });
    }

    private void showUpdateDialog(final UpdateManager.CheckResult result) {
        if (isFinishing() || isDestroyed() || result.update == null) {
            return;
        }
        if (updateDialog != null && updateDialog.isShowing()) {
            return;
        }
        final UpdateManager.UpdateInfo update = result.update;
        StringBuilder message = new StringBuilder();
        message.append("Установлена версия ").append(result.currentVersion)
                .append(", доступна версия ").append(update.versionName).append(".");
        if (update.apkSize > 0) {
            message.append("\nРазмер обновления: ")
                    .append(Formatter.formatShortFileSize(this, update.apkSize)).append(".");
        }
        String notes = update.notes == null ? "" : update.notes.trim();
        if (!notes.isEmpty()) {
            if (notes.length() > 1500) {
                notes = notes.substring(0, 1500).trim() + "…";
            }
            message.append("\n\nЧто нового:\n").append(notes);
        }
        updateDialog = new AlertDialog.Builder(this)
                .setTitle("Доступно обновление " + update.versionName)
                .setMessage(message.toString())
                .setPositiveButton("Обновить", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        startUpdateDownload(update);
                    }
                })
                .setNegativeButton("Позже", null)
                .show();
    }

    private void startUpdateDownload(final UpdateManager.UpdateInfo update) {
        if (updateDownloadRunning) {
            showStatus("Загрузка обновления уже идёт…", false);
            return;
        }
        if (updateExecutor == null || updateExecutor.isShutdown()) {
            return;
        }
        updateDownloadRunning = true;
        final ProgressDialog progress = new ProgressDialog(this);
        progress.setTitle("Обновление " + update.versionName);
        progress.setMessage("Загрузка обновления…");
        progress.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);
        progress.setMax(100);
        progress.setProgress(0);
        progress.setCancelable(false);
        progress.setCanceledOnTouchOutside(false);
        progress.show();
        downloadDialog = progress;

        final Context appContext = getApplicationContext();
        updateExecutor.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    final File apk = UpdateManager.downloadApk(appContext, update,
                            new UpdateManager.ProgressListener() {
                                @Override
                                public void onProgress(final int percent) {
                                    mainHandler.post(new Runnable() {
                                        @Override
                                        public void run() {
                                            if (downloadDialog == progress && progress.isShowing()) {
                                                progress.setProgress(Math.max(0, Math.min(100, percent)));
                                            }
                                        }
                                    });
                                }
                            });
                    postUi(new Runnable() {
                        @Override
                        public void run() {
                            updateDownloadRunning = false;
                            dismissDownloadDialog();
                            if (isFinishing() || isDestroyed()) {
                                return;
                            }
                            showStatus("Обновление " + update.versionName + " загружено.", false);
                            promptInstallDownloadedApk(apk);
                        }
                    });
                } catch (final Exception e) {
                    postUi(new Runnable() {
                        @Override
                        public void run() {
                            updateDownloadRunning = false;
                            dismissDownloadDialog();
                            if (isFinishing() || isDestroyed()) {
                                return;
                            }
                            String msg = e.getMessage();
                            if (msg == null || msg.trim().isEmpty()) {
                                msg = e.getClass().getSimpleName();
                            }
                            showErrorDialog("Не удалось скачать обновление",
                                    "Проверьте подключение к интернету и попробуйте ещё раз.\n\n" + msg);
                        }
                    });
                }
            }
        });
    }

    private void dismissDownloadDialog() {
        if (downloadDialog != null) {
            try {
                downloadDialog.dismiss();
            } catch (Exception ignored) {
            }
            downloadDialog = null;
        }
    }

    private void promptInstallDownloadedApk(File apk) {
        if (apk == null || !apk.exists()) {
            showStatus("Файл обновления не найден. Попробуйте проверить обновления ещё раз.", true);
            return;
        }
        if (Build.VERSION.SDK_INT >= 26 && !getPackageManager().canRequestPackageInstalls()) {
            waitingInstallPermission = true;
            pendingInstallApk = apk;
            showStatus("Разрешите Raccoon Print Service установку неизвестных приложений — "
                    + "после этого откроется установщик.", false);
            try {
                Intent intent = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + getPackageName()));
                startActivity(intent);
            } catch (Exception e) {
                waitingInstallPermission = false;
                pendingInstallApk = null;
                showErrorDialog("Не удалось открыть настройки разрешения",
                        "Разрешите установку из неизвестных источников в настройках Android "
                                + "для Raccoon Print Service и нажмите «Проверить обновления» ещё раз.\n\n"
                                + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
            }
            return;
        }
        startUpdateInstall(apk);
    }

    private void resumePendingInstallIfNeeded() {
        if (!waitingInstallPermission) {
            return;
        }
        waitingInstallPermission = false;
        File apk = pendingInstallApk;
        pendingInstallApk = null;
        if (apk == null || !apk.exists()) {
            return;
        }
        boolean allowed = Build.VERSION.SDK_INT < 26 || getPackageManager().canRequestPackageInstalls();
        if (allowed) {
            startUpdateInstall(apk);
        } else {
            showStatus("Без разрешения «Установка неизвестных приложений» обновление установить нельзя.", true);
        }
    }

    private void startUpdateInstall(final File apk) {
        if (apk == null || !apk.exists()) {
            showStatus("Файл обновления не найден. Проверьте обновления ещё раз.", true);
            return;
        }
        if (installRunning) {
            showStatus("Установка обновления уже выполняется…", false);
            return;
        }
        if (updateExecutor == null || updateExecutor.isShutdown()) {
            return;
        }
        installRunning = true;
        showStatus("Подготовка обновления к установке…", false);
        final Context appContext = getApplicationContext();
        updateExecutor.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    UpdateInstaller.install(appContext, apk);
                    postUi(new Runnable() {
                        @Override
                        public void run() {
                            showStatus("Система запросит подтверждение установки. "
                                    + "Нажмите «Установить», чтобы обновить приложение.", false);
                        }
                    });
                } catch (final Exception e) {
                    postUi(new Runnable() {
                        @Override
                        public void run() {
                            installRunning = false;
                            String msg = e.getMessage();
                            if (msg == null || msg.trim().isEmpty()) {
                                msg = e.getClass().getSimpleName();
                            }
                            showStatus("Не удалось запустить установку обновления: " + msg, true);
                            showErrorDialog("Не удалось запустить установку обновления",
                                    "Скачайте APK со страницы релизов GitHub и установите вручную.\n\n"
                                            + msg);
                        }
                    });
                }
            }
        });
    }

    private void handleInstallResult(boolean success, String message) {
        installRunning = false;
        if (isFinishing() || isDestroyed()) {
            return;
        }
        showStatus(message, !success);
    }

    private void showErrorDialog(String title, String message) {
        if (isFinishing() || isDestroyed()) {
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton("Ок", null)
                .show();
    }

    // ---------------------------------------------------------------------
    // UI helpers
    // ---------------------------------------------------------------------

    private void startBusy(String message) {
        busy = true;
        setButtonsEnabled(false);
        showStatus(message, false);
    }

    private void endBusy() {
        busy = false;
        setButtonsEnabled(true);
    }

    private void setButtonsEnabled(boolean enabled) {
        if (scanButton != null) {
            scanButton.setEnabled(enabled);
        }
        if (addPrinterButton != null) {
            addPrinterButton.setEnabled(enabled);
        }
        if (printOptionsButton != null) {
            printOptionsButton.setEnabled(enabled);
        }
        if (printerList != null) {
            setViewTreeEnabled(printerList, enabled);
        }
    }

    private void showStatus(String text, boolean error) {
        statusView.setText(text);
        statusView.setTextColor(error ? COLOR_STATUS_ERROR : COLOR_STATUS_NORMAL);
    }

    private void postUi(final Runnable action) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (!isFinishing() && !isDestroyed()) {
                    action.run();
                }
            }
        });
    }

    private void hideKeyboard() {
        View focus = getCurrentFocus();
        if (focus == null) {
            return;
        }
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.hideSoftInputFromWindow(focus.getWindowToken(), 0);
        }
        focus.clearFocus();
    }
}
