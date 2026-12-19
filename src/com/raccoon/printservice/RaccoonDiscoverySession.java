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
            if (existing.mediaDefault != null && !existing.mediaDefault.isEmpty()) {
                fresh.mediaDefault = existing.mediaDefault;
            }
            if (existing.sidesDefault != null && !existing.sidesDefault.isEmpty()) {
                fresh.sidesDefault = existing.sidesDefault;
            }
            if (existing.colorModes != null && !existing.colorModes.isEmpty()) {
                fresh.colorModes = new ArrayList<>(existing.colorModes);
            }
            if (existing.colorDefault != null && !existing.colorDefault.isEmpty()) {
                fresh.colorDefault = existing.colorDefault;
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
                if (manual && !Prefs.isManualConfigured(prefs)) {
                    continue;
                }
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

        // ---- Paper sizes: advertise what the printer actually reports --------
        List<MediaProfiles.Profile> papers = new ArrayList<>();
        if (ep.mediaSupported != null) {
            for (String keyword : ep.mediaSupported) {
                MediaProfiles.Profile profile = MediaProfiles.resolve(keyword);
                if (profile == null) {
                    continue;
                }
                boolean duplicate = false;
                for (MediaProfiles.Profile known : papers) {
                    if (known.keyword.equalsIgnoreCase(profile.keyword)) {
                        duplicate = true;
                        break;
                    }
                }
                if (!duplicate) {
                    papers.add(profile);
                }
                if (papers.size() >= 64) {
                    break;
                }
            }
        }
        if (papers.isEmpty()) {
            for (MediaProfiles.Profile p : MediaProfiles.builtIn()) {
                papers.add(p);
            }
        }
        int defaultPaper = 0;
        String mediaDefault = ep.mediaDefault == null ? "" : ep.mediaDefault.trim();
        if (!mediaDefault.isEmpty()) {
            for (int i = 0; i < papers.size(); i++) {
                if (papers.get(i).keyword.equalsIgnoreCase(mediaDefault)) {
                    defaultPaper = i;
                    break;
                }
            }
        }
        for (int i = 0; i < papers.size(); i++) {
            MediaProfiles.Profile p = papers.get(i);
            PrintAttributes.MediaSize size = new PrintAttributes.MediaSize(
                    p.keyword, p.label, p.widthMils, p.heightMils);
            builder.addMediaSize(size, i == defaultPaper);
        }

        // ---- Resolutions ------------------------------------------------------
        List<Integer> dpiList = new ArrayList<>();
        boolean pdfChosen = ep.supportsPdf();
        int preferredDpi;
        if (pdfChosen) {
            // PDF is sent as vector data; a single nominal resolution is enough.
            preferredDpi = 600;
            addDpi(dpiList, 600);
        } else {
            if (ep.supportsUrf()) {
                addUrfResolutions(ep, dpiList);
            }
            if (ep.supportsPwg()) {
                addPwgResolutions(ep, dpiList);
            }
            preferredDpi = ep.supportsUrf() ? ep.urfDpi()
                    : (ep.supportsPwg() ? ep.pwgDpi() : 600);
            if (dpiList.isEmpty()) {
                addDpi(dpiList, preferredDpi);
            }
            if (!dpiList.contains(preferredDpi)) {
                preferredDpi = dpiList.get(0);
            }
        }
        java.util.Collections.sort(dpiList);
        int defaultDpi = dpiList.contains(preferredDpi) ? preferredDpi : dpiList.get(0);
        for (Integer dpi : dpiList) {
            int value = dpi.intValue();
            builder.addResolution(new PrintAttributes.Resolution(
                    "dpi_" + value, value + " dpi", value, value), value == defaultDpi);
        }
        builder.setMinMargins(new PrintAttributes.Margins(0, 0, 0, 0));

        // ---- Colour modes -----------------------------------------------------
        boolean color = ep.supportsColorOutput();
        if (color) {
            int defaultColor = "monochrome".equalsIgnoreCase(ep.colorDefault)
                    ? PrintAttributes.COLOR_MODE_MONOCHROME
                    : PrintAttributes.COLOR_MODE_COLOR;
            builder.setColorModes(
                    PrintAttributes.COLOR_MODE_COLOR | PrintAttributes.COLOR_MODE_MONOCHROME,
                    defaultColor);
        } else {
            builder.setColorModes(PrintAttributes.COLOR_MODE_MONOCHROME,
                    PrintAttributes.COLOR_MODE_MONOCHROME);
        }

        // ---- Duplex (API 23+) -------------------------------------------------
        // If the printer has no hardware duplexer, still offer both duplex
        // modes: Raccoon prints even pages, asks to flip the stack, then
        // prints odd pages (manual two-pass duplex).
        if (android.os.Build.VERSION.SDK_INT >= 23) {
            int modes = PrintAttributes.DUPLEX_MODE_NONE;
            int defaultMode = PrintAttributes.DUPLEX_MODE_NONE;
            boolean hwLong = ep.supportsTwoSidedLongEdge();
            boolean hwShort = ep.supportsTwoSidedShortEdge();
            boolean manual = !hwLong && !hwShort;
            boolean longEdge = hwLong || manual;
            boolean shortEdge = hwShort || manual;
            if (longEdge) {
                modes |= PrintAttributes.DUPLEX_MODE_LONG_EDGE;
            }
            if (shortEdge) {
                modes |= PrintAttributes.DUPLEX_MODE_SHORT_EDGE;
            }
            if (!manual) {
                String sidesDefault = ep.sidesDefault == null ? ""
                        : ep.sidesDefault.trim().toLowerCase(Locale.ROOT);
                if ("two-sided-short-edge".equals(sidesDefault) && shortEdge) {
                    defaultMode = PrintAttributes.DUPLEX_MODE_SHORT_EDGE;
                } else if ("two-sided-long-edge".equals(sidesDefault) && longEdge) {
                    defaultMode = PrintAttributes.DUPLEX_MODE_LONG_EDGE;
                } else if ("two-sided".equals(sidesDefault) && (longEdge || shortEdge)) {
                    defaultMode = longEdge ? PrintAttributes.DUPLEX_MODE_LONG_EDGE
                            : PrintAttributes.DUPLEX_MODE_SHORT_EDGE;
                }
            }
            builder.setDuplexModes(modes, defaultMode);
        }
        return builder.build();
    }

    private static void addDpi(List<Integer> list, int dpi) {
        if (dpi >= 72 && dpi <= 1200 && !list.contains(dpi)) {
            list.add(dpi);
        }
    }

    private static void addUrfResolutions(PrinterEndpoint ep, List<Integer> list) {
        if (ep.urfSupported != null) {
            for (String token : ep.urfSupported) {
                if (token == null) {
                    continue;
                }
                String t = token.trim().toUpperCase(Locale.ROOT);
                if (t.contains("RS600")) {
                    addDpi(list, 600);
                }
                if (t.contains("RS300")) {
                    addDpi(list, 300);
                }
            }
        }
    }

    private static void addPwgResolutions(PrinterEndpoint ep, List<Integer> list) {
        if (ep.pwgResolutions == null) {
            return;
        }
        for (String res : ep.pwgResolutions) {
            if (res == null) {
                continue;
            }
            String value = res.trim().toLowerCase(Locale.ROOT);
            int sep = value.indexOf('x');
            if (sep <= 0) {
                continue;
            }
            try {
                int x = Integer.parseInt(value.substring(0, sep).trim());
                int y = Integer.parseInt(value.substring(sep + 1).trim());
                if (x == y) {
                    addDpi(list, x);
                }
            } catch (NumberFormatException ignored) {
            }
        }
    }
}
