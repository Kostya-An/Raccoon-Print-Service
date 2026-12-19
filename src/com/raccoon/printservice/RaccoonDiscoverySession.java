package com.raccoon.printservice;

import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.print.PrintAttributes;
import android.print.PrinterCapabilitiesInfo;
import android.print.PrinterId;
import android.print.PrinterInfo;
import android.printservice.PrinterDiscoverySession;
import android.util.Log;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

/**
 * Advertises all known printers to Android's print framework: the manually
 * configured printer plus every IPP printer discovered on the local network
 * via DNS-SD ({@code _ipp._tcp}) and the subnet scanner.
 *
 * <p>Discovery results are cached in {@link Prefs} so they survive service
 * restarts and are available to {@link PrintJobProcessor} when a job is
 * queued.  Each printer is probed with IPP Get-Printer-Attributes to learn
 * which document formats it accepts (PDF, Apple Raster/URF, PWG Raster).</p>
 */
public class RaccoonDiscoverySession extends PrinterDiscoverySession {

    private static final String TAG = "RaccoonDiscovery";
    private static final long MANUAL_PROBE_COOLDOWN_MS = 60_000L;
    private static final long MDNS_PROBE_COOLDOWN_MS = 30_000L;

    private final RaccoonPrintService service;
    private final SharedPreferences prefs;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService probeExecutor;
    private final Set<String> probing = new HashSet<>();
    private MdnsBrowser browser;
    private boolean discoveryStarted;
    private boolean destroyed;

    private final SharedPreferences.OnSharedPreferenceChangeListener listener =
            new SharedPreferences.OnSharedPreferenceChangeListener() {
                @Override
                public void onSharedPreferenceChanged(SharedPreferences sharedPreferences, String key) {
                    if (destroyed || !discoveryStarted) {
                        return;
                    }
                    scheduleUpdate();
                }
            };

    private final Runnable updateRunnable = new Runnable() {
        @Override
        public void run() {
            updatePrinters();
        }
    };

    public RaccoonDiscoverySession(RaccoonPrintService service) {
        this.service = service;
        this.prefs = Prefs.get(service);
        this.probeExecutor = Executors.newFixedThreadPool(3, new ThreadFactory() {
            @Override
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, "RaccoonDiscoveryProbe");
                t.setDaemon(true);
                return t;
            }
        });
        prefs.registerOnSharedPreferenceChangeListener(listener);
    }

    @Override
    public void onStartPrinterDiscovery(List<PrinterId> priorityList) {
        discoveryStarted = true;
        updatePrinters();
        startMdns();
        // Refresh the manual printer's capabilities in the background.
        PrinterEndpoint manual = Prefs.getManualPrinter(prefs);
        if (manual.host != null && !manual.host.isEmpty()) {
            probeEndpointAsync(manual, false);
        }
    }

    @Override
    public void onStopPrinterDiscovery() {
        discoveryStarted = false;
        stopMdns();
    }

    @Override
    public void onValidatePrinters(List<PrinterId> printerIds) {
        scheduleUpdate();
    }

    @Override
    public void onStartPrinterStateTracking(PrinterId printerId) {
        if (printerId != null) {
            PrinterEndpoint ep = Prefs.findById(prefs, printerId.getLocalId());
            if (ep != null) {
                probeEndpointAsync(ep, false);
            }
        }
        scheduleUpdate();
    }

    @Override
    public void onStopPrinterStateTracking(PrinterId printerId) {
        // Raccoon reports printers as idle; reachability is checked on print.
    }

    @Override
    public void onDestroy() {
        destroyed = true;
        discoveryStarted = false;
        stopMdns();
        prefs.unregisterOnSharedPreferenceChangeListener(listener);
        probeExecutor.shutdownNow();
    }

    // ---------------------------------------------------------------------
    // mDNS browsing
    // ---------------------------------------------------------------------

    private void startMdns() {
        stopMdns();
        browser = new MdnsBrowser(service);
        browser.start(new MdnsBrowser.Listener() {
            @Override
            public void onPrinterService(final MdnsBrowser.MdnsService mdnsService) {
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        handleMdnsService(mdnsService);
                    }
                });
            }

            @Override
            public void onServiceLost(String serviceName) {
                // Cached printers stay listed until the next discovery; stale
                // entries are simply reported as unavailable when probed.
            }
        });
    }

    private void stopMdns() {
        if (browser != null) {
            browser.stop();
            browser = null;
        }
    }

    private void handleMdnsService(MdnsBrowser.MdnsService svc) {
        if (destroyed || !discoveryStarted || svc == null || svc.host.isEmpty()) {
            return;
        }
        PrinterEndpoint fresh = svc.toEndpoint();
        PrinterEndpoint existing = Prefs.findById(prefs, fresh.id);
        if (existing != null) {
            // Keep previously learned IPP capabilities until the fresh probe answers.
            if (existing.formats != null && !existing.formats.isEmpty()) {
                fresh.formats = new ArrayList<>(existing.formats);
                for (String f : svc.toEndpoint().formats) {
                    if (!fresh.formats.contains(f)) {
                        fresh.formats.add(f);
                    }
                }
            }
            if (existing.urfSupported != null && !existing.urfSupported.isEmpty()) {
                fresh.urfSupported = new ArrayList<>(existing.urfSupported);
            }
            if (existing.pwgTypes != null && !existing.pwgTypes.isEmpty()) {
                fresh.pwgTypes = new ArrayList<>(existing.pwgTypes);
            }
            if (existing.pwgResolutions != null && !existing.pwgResolutions.isEmpty()) {
                fresh.pwgResolutions = new ArrayList<>(existing.pwgResolutions);
            }
            if (existing.sidesSupported != null && !existing.sidesSupported.isEmpty()) {
                fresh.sidesSupported = new ArrayList<>(existing.sidesSupported);
            }
            if (existing.mediaSupported != null && !existing.mediaSupported.isEmpty()) {
                fresh.mediaSupported = new ArrayList<>(existing.mediaSupported);
            }
            fresh.colorSupported = existing.colorSupported;
            fresh.duplexSupported = existing.duplexSupported;
            if (existing.model != null && !existing.model.trim().isEmpty()) {
                fresh.model = existing.model;
            }
            if (existing.name != null && !existing.name.trim().isEmpty()
                    && (fresh.name == null || fresh.name.trim().isEmpty())) {
                fresh.name = existing.name;
            }
            fresh.updatedAt = existing.updatedAt;
        } else {
            // Not probed yet: force the first IPP capability query immediately.
            fresh.updatedAt = 0L;
        }
        Prefs.upsertPrinter(prefs, fresh);
        scheduleUpdate();
        probeEndpointAsync(fresh, true);
    }

    // ---------------------------------------------------------------------
    // IPP capability probing
    // ---------------------------------------------------------------------

    private void probeEndpointAsync(final PrinterEndpoint endpoint, final boolean fromMdns) {
        if (destroyed || endpoint == null || endpoint.host == null || endpoint.host.isEmpty()) {
            return;
        }
        final String id = endpoint.id;
        if (probing.contains(id)) {
            return;
        }
        long now = System.currentTimeMillis();
        boolean hasFormats = endpoint.formats != null && !endpoint.formats.isEmpty();
        if (fromMdns && hasFormats && endpoint.reachable
                && now - endpoint.updatedAt < MDNS_PROBE_COOLDOWN_MS) {
            return;
        }
        if (!fromMdns && hasFormats && endpoint.reachable
                && now - endpoint.updatedAt < MANUAL_PROBE_COOLDOWN_MS) {
            return;
        }
        probing.add(id);
        final String host = endpoint.host;
        final int port = endpoint.port;
        final String path = endpoint.path;
        try {
            probeExecutor.execute(new Runnable() {
                @Override
                public void run() {
                    final IppClient.PrinterStatus status =
                            IppClient.getPrinterStatus(host, port, path, 3500, 7000);
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            probing.remove(id);
                            if (destroyed) {
                                return;
                            }
                            PrinterEndpoint target = Prefs.findById(prefs, id);
                            if (target == null) {
                                return;
                            }
                            target.applyStatus(status);
                            Prefs.updatePrinter(prefs, target);
                            if (discoveryStarted) {
                                scheduleUpdate();
                            }
                        }
                    });
                }
            });
        } catch (RuntimeException e) {
            probing.remove(id);
            Log.w(TAG, "probe rejected", e);
        }
    }

    // ---------------------------------------------------------------------
    // Publishing printers to Android
    // ---------------------------------------------------------------------

    private void scheduleUpdate() {
        if (destroyed) {
            return;
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            updatePrinters();
        } else {
            mainHandler.post(updateRunnable);
        }
    }

    private void updatePrinters() {
        if (destroyed) {
            return;
        }
        try {
            List<PrinterEndpoint> endpoints = Prefs.getPrinters(prefs);
            List<PrinterInfo> infos = new ArrayList<>();
            for (PrinterEndpoint ep : endpoints) {
                if (ep == null || ep.id == null || ep.id.isEmpty()) {
                    continue;
                }
                boolean manual = PrinterEndpoint.MANUAL_ID.equals(ep.id);
                boolean configured = ep.host != null && !ep.host.isEmpty();
                if (!configured && !manual) {
                    continue;
                }
                PrinterId printerId = service.generatePrinterId(ep.id);
                int status;
                if (!configured) {
                    status = PrinterInfo.STATUS_UNAVAILABLE;
                } else if (manual) {
                    // Keep the manual printer selectable like before; the real
                    // check happens when a job is sent.
                    status = PrinterInfo.STATUS_IDLE;
                } else {
                    status = ep.reachable ? PrinterInfo.STATUS_IDLE : PrinterInfo.STATUS_UNAVAILABLE;
                }
                String name = ep.name == null || ep.name.trim().isEmpty()
                        ? (configured ? ep.host : "Raccoon Printer") : ep.name.trim();
                PrinterInfo info = new PrinterInfo.Builder(printerId, name, status)
                        .setDescription(buildDescription(ep, manual))
                        .setCapabilities(buildCapabilities(printerId, ep))
                        .build();
                infos.add(info);
            }
            if (!infos.isEmpty()) {
                addPrinters(infos);
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "cannot publish printers", e);
        }
    }

    private static String buildDescription(PrinterEndpoint ep, boolean manual) {
        StringBuilder sb = new StringBuilder("Raccoon • ");
        if (ep.host == null || ep.host.isEmpty()) {
            sb.append("Укажите IP-адрес принтера в настройках Raccoon");
            return sb.toString();
        }
        sb.append(ep.formatDescription());
        sb.append(" • ").append(Prefs.authority(ep.host, ep.port)).append(ep.path);
        if (ep.model != null && !ep.model.trim().isEmpty()
                && !ep.model.trim().equalsIgnoreCase(ep.name == null ? "" : ep.name.trim())) {
            sb.append(" • ").append(ep.model.trim());
        }
        if (manual) {
            sb.append(" • вручную");
        } else if (!ep.reachable) {
            sb.append(" • не в сети");
        }
        return sb.toString();
    }

    private static PrinterCapabilitiesInfo buildCapabilities(PrinterId printerId,
                                                             PrinterEndpoint ep) {
        PrinterCapabilitiesInfo.Builder builder =
                new PrinterCapabilitiesInfo.Builder(printerId);
        builder.addMediaSize(PrintAttributes.MediaSize.ISO_A4, true);
        builder.addMediaSize(PrintAttributes.MediaSize.NA_LETTER, false);
        builder.addMediaSize(PrintAttributes.MediaSize.NA_LEGAL, false);
        builder.addMediaSize(PrintAttributes.MediaSize.ISO_A5, false);
        builder.addMediaSize(PrintAttributes.MediaSize.ISO_B5, false);
        builder.addMediaSize(PrintAttributes.MediaSize.JIS_B5, false);
        builder.addMediaSize(PrintAttributes.MediaSize.NA_FOOLSCAP, false);
        builder.addMediaSize(new PrintAttributes.MediaSize(
                "ISO_DL", "iso_dl_110x220mm", 4331, 8661), false);
        builder.addMediaSize(PrintAttributes.MediaSize.ISO_C5, false);
        builder.addMediaSize(PrintAttributes.MediaSize.NA_MONARCH, false);
        builder.addMediaSize(PrintAttributes.MediaSize.NA_INDEX_4X6, false);

        int dpi;
        if (ep.formats == null || ep.formats.isEmpty() || ep.supportsPdf()) {
            dpi = 600;
        } else if (ep.supportsUrf()) {
            dpi = ep.urfDpi();
        } else if (ep.supportsPwg()) {
            dpi = ep.pwgDpi();
        } else {
            dpi = 600;
        }
        builder.addResolution(new PrintAttributes.Resolution(
                dpi + "dpi", dpi + " dpi", dpi, dpi), true);
        builder.setMinMargins(new PrintAttributes.Margins(0, 0, 0, 0));

        boolean color = ep.supportsPdf() && ep.colorSupported;
        if (color) {
            builder.setColorModes(
                    PrintAttributes.COLOR_MODE_COLOR | PrintAttributes.COLOR_MODE_MONOCHROME,
                    PrintAttributes.COLOR_MODE_COLOR);
        } else {
            builder.setColorModes(PrintAttributes.COLOR_MODE_MONOCHROME,
                    PrintAttributes.COLOR_MODE_MONOCHROME);
        }
        if (android.os.Build.VERSION.SDK_INT >= 23) {
            // setDuplexModes was added in Android 6.0 (API 23)
            builder.setDuplexModes(PrintAttributes.DUPLEX_MODE_NONE,
                    PrintAttributes.DUPLEX_MODE_NONE);
        }
        return builder.build();
    }
}
