package com.raccoon.printservice;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Small DNS-SD browser for IPP printers ({@code _ipp._tcp.local.}) built on
 * Android's {@link NsdManager}.  All callbacks are delivered on the main thread.
 */
public final class MdnsBrowser {

    private static final String TAG = "RaccoonMdns";
    private static final String SERVICE_TYPE = "_ipp._tcp.";
    private static final int MAX_QUEUE = 64;

    public interface Listener {
        void onPrinterService(MdnsService service);

        void onServiceLost(String serviceName);
    }

    /** Resolved mDNS service plus its parsed TXT attributes. */
    public static final class MdnsService {
        public final String serviceName;
        public final String host;
        public final int port;
        public final String path;
        public final String model;
        public final String product;
        public final String note;
        public final String txtPdl;
        public final String txtUrf;
        public final Map<String, String> txt;

        MdnsService(String serviceName, String host, int port, String path,
                    String model, String product, String note, String txtPdl,
                    String txtUrf, Map<String, String> txt) {
            this.serviceName = serviceName == null ? "" : serviceName;
            this.host = host == null ? "" : host;
            this.port = port;
            this.path = path == null || path.isEmpty() ? "/ipp/print" : path;
            this.model = model == null ? "" : model;
            this.product = product == null ? "" : product;
            this.note = note == null ? "" : note;
            this.txtPdl = txtPdl == null ? "" : txtPdl;
            this.txtUrf = txtUrf == null ? "" : txtUrf;
            this.txt = txt;
        }

        public String displayName() {
            if (!model.trim().isEmpty()) {
                return model.trim();
            }
            if (!product.trim().isEmpty()) {
                return product.trim();
            }
            if (!note.trim().isEmpty()) {
                return note.trim();
            }
            if (!serviceName.trim().isEmpty()) {
                return serviceName.replace("_", " ").trim();
            }
            return host;
        }

        /** Converts a resolved mDNS service into a PrinterEndpoint. */
        public PrinterEndpoint toEndpoint() {
            PrinterEndpoint ep = new PrinterEndpoint();
            ep.host = host;
            ep.port = port > 0 ? port : 631;
            ep.path = path;
            ep.id = PrinterEndpoint.networkId(ep.host, ep.port, ep.path);
            ep.name = displayName();
            ep.model = model.trim().isEmpty() ? displayName() : model.trim();
            ep.location = note.trim();
            ep.source = PrinterEndpoint.SOURCE_MDNS;
            ep.reachable = true;
            ep.updatedAt = System.currentTimeMillis();

            // pdl is a comma separated list: "application/pdf,image/urf,image/pwg-raster"
            if (!txtPdl.isEmpty()) {
                for (String part : txtPdl.split(",")) {
                    String f = part.trim().toLowerCase(Locale.ROOT);
                    if (!f.isEmpty() && !ep.formats.contains(f)) {
                        ep.formats.add(f);
                    }
                }
            }
            if (!txtUrf.isEmpty()) {
                splitTokens(txtUrf, ep.urfSupported);
                if (!ep.formats.contains(PrinterEndpoint.FORMAT_URF)) {
                    ep.formats.add(PrinterEndpoint.FORMAT_URF);
                }
            }
            if (!ep.formats.contains(PrinterEndpoint.FORMAT_URF) && ep.urfSupported.isEmpty()) {
                // No pdl/URF TXT keys at all: most _ipp._tcp printers on home
                // networks are AirPrint devices, keep URF as candidate until IPP answers.
                if (txt.isEmpty()) {
                    ep.formats.add(PrinterEndpoint.FORMAT_URF);
                }
            }
            return ep;
        }

        private static void splitTokens(String value, java.util.List<String> out) {
            if (value == null) {
                return;
            }
            for (String token : value.split("[,\\s]+")) {
                String t = token.trim();
                if (!t.isEmpty() && !out.contains(t)) {
                    out.add(t);
                }
            }
        }
    }

    private final Context context;
    private final NsdManager nsdManager;
    private final WifiManager.MulticastLock multicastLock;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private Listener listener;
    private NsdManager.DiscoveryListener discoveryListener;
    private boolean started;
    private volatile boolean stopped = true;

    private final ArrayDeque<NsdServiceInfo> resolveQueue = new ArrayDeque<>();
    private final Set<String> knownNames = new HashSet<>();
    private boolean resolving;
    private String resolvingName;
    private NsdManager.ResolveListener activeResolveListener;

    public MdnsBrowser(Context context) {
        this.context = context.getApplicationContext();
        this.nsdManager = (NsdManager) this.context.getSystemService(Context.NSD_SERVICE);
        WifiManager wifi = (WifiManager) this.context.getSystemService(Context.WIFI_SERVICE);
        WifiManager.MulticastLock lock = null;
        if (wifi != null) {
            try {
                lock = wifi.createMulticastLock("raccoon-mdns");
                lock.setReferenceCounted(false);
            } catch (RuntimeException e) {
                lock = null;
            }
        }
        this.multicastLock = lock;
    }

    public void start(Listener listener) {
        if (started || nsdManager == null) {
            return;
        }
        this.listener = listener;
        stopped = false;
        started = true;
        if (multicastLock != null) {
            try {
                multicastLock.acquire();
            } catch (RuntimeException e) {
                Log.w(TAG, "multicast lock unavailable", e);
            }
        }
        discoveryListener = new NsdManager.DiscoveryListener() {
            @Override
            public void onDiscoveryStarted(String regType) {
            }

            @Override
            public void onServiceFound(NsdServiceInfo serviceInfo) {
                if (stopped || serviceInfo == null) {
                    return;
                }
                String name = serviceInfo.getServiceName();
                if (name == null || knownNames.contains(name) || resolveQueue.size() >= MAX_QUEUE) {
                    return;
                }
                knownNames.add(name);
                resolveQueue.addLast(serviceInfo);
                resolveNext();
            }

            @Override
            public void onServiceLost(NsdServiceInfo serviceInfo) {
                if (stopped || serviceInfo == null) {
                    return;
                }
                String name = serviceInfo.getServiceName();
                knownNames.remove(name);
                if (listener != null && name != null) {
                    listener.onServiceLost(name);
                }
            }

            @Override
            public void onDiscoveryStopped(String serviceType) {
            }

            @Override
            public void onStartDiscoveryFailed(String serviceType, int errorCode) {
                Log.w(TAG, "mDNS start failed: " + errorCode);
                cleanup();
            }

            @Override
            public void onStopDiscoveryFailed(String serviceType, int errorCode) {
                Log.w(TAG, "mDNS stop failed: " + errorCode);
            }
        };
        try {
            nsdManager.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discoveryListener);
        } catch (RuntimeException e) {
            Log.w(TAG, "mDNS discovery failed to start", e);
            cleanup();
        }
    }

    public void stop() {
        stopped = true;
        started = false;
        resolveQueue.clear();
        knownNames.clear();
        resolving = false;
        resolvingName = null;
        NsdManager.DiscoveryListener dl = discoveryListener;
        discoveryListener = null;
        if (dl != null && nsdManager != null) {
            try {
                nsdManager.stopServiceDiscovery(dl);
            } catch (RuntimeException ignored) {
            }
        }
        if (multicastLock != null && multicastLock.isHeld()) {
            try {
                multicastLock.release();
            } catch (RuntimeException ignored) {
            }
        }
        listener = null;
    }

    private void resolveNext() {
        if (stopped || resolving || nsdManager == null) {
            return;
        }
        final NsdServiceInfo info = resolveQueue.pollFirst();
        if (info == null) {
            return;
        }
        resolving = true;
        resolvingName = info.getServiceName();
        NsdManager.ResolveListener resolveListener = new NsdManager.ResolveListener() {
            @Override
            public void onResolveFailed(NsdServiceInfo serviceInfo, int errorCode) {
                if (activeResolveListener != this) {
                    return;
                }
                Log.w(TAG, "resolve failed " + (serviceInfo == null ? "?" : serviceInfo.getServiceName())
                        + ": " + errorCode);
                finalizeResolve();
            }

            @Override
            public void onServiceResolved(NsdServiceInfo serviceInfo) {
                if (activeResolveListener != this) {
                    return;
                }
                if (!stopped && serviceInfo != null && listener != null) {
                    MdnsService service = parse(serviceInfo);
                    if (service != null && !service.host.isEmpty()) {
                        MdnsService copy = service;
                        Listener l = listener;
                        if (l != null) {
                            l.onPrinterService(copy);
                        }
                    }
                }
                finalizeResolve();
            }
        };
        activeResolveListener = resolveListener;
        try {
            // API 21..33 signature; on API 34+ this overload still exists.
            nsdManager.resolveService(info, resolveListener);
        } catch (RuntimeException e) {
            Log.w(TAG, "resolveService threw", e);
            finalizeResolve();
        }
    }

    private void finalizeResolve() {
        activeResolveListener = null;
        resolving = false;
        resolvingName = null;
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                resolveNext();
            }
        });
    }

    private static MdnsService parse(NsdServiceInfo info) {
        try {
            Map<String, byte[]> rawAttrs = info.getAttributes();
            Map<String, String> txt = new HashMap<>();
            if (rawAttrs != null) {
                for (Map.Entry<String, byte[]> e : rawAttrs.entrySet()) {
                    if (e.getKey() == null || e.getValue() == null) {
                        continue;
                    }
                    txt.put(e.getKey(), new String(e.getValue(), java.nio.charset.StandardCharsets.UTF_8));
                }
            }
            String host = "";
            if (info.getHost() != null) {
                host = info.getHost().getHostAddress();
            }
            if (host == null || host.isEmpty()) {
                return null;
            }
            String path = txtGet(txt, "rp");
            if (path == null || path.trim().isEmpty()) {
                path = "/ipp/print";
            } else {
                path = path.trim();
                if (!path.startsWith("/")) {
                    path = "/" + path;
                }
            }
            String model = txtGet(txt, "ty");
            if (model == null || model.trim().isEmpty()) {
                model = txtGet(txt, "usb_MDL");
            }
            String product = txtGet(txt, "product");
            if (product == null) {
                product = "";
            }
            String note = txtGet(txt, "note");
            if (note == null) {
                note = "";
            }
            String pdl = txtGet(txt, "pdl");
            if (pdl == null) {
                pdl = "";
            }
            String urf = txtGet(txt, "URF");
            if (urf == null) {
                urf = txtGet(txt, "urf");
            }
            if (urf == null) {
                urf = "";
            }
            int port = info.getPort();
            if (port <= 0) {
                port = 631;
            }
            return new MdnsService(info.getServiceName(), host, port, path,
                    model == null ? "" : model, product, note, pdl, urf, txt);
        } catch (RuntimeException e) {
            Log.w(TAG, "cannot parse mDNS service", e);
            return null;
        }
    }

    /** Case-insensitive TXT lookup (DNS-SD keys are case-insensitive). */
    private static String txtGet(Map<String, String> txt, String key) {
        if (txt == null || key == null) {
            return null;
        }
        if (txt.containsKey(key)) {
            return txt.get(key);
        }
        for (Map.Entry<String, String> e : txt.entrySet()) {
            if (e.getKey() != null && e.getKey().equalsIgnoreCase(key)) {
                return e.getValue();
            }
        }
        return null;
    }

    private void cleanup() {
        stop();
    }
}
