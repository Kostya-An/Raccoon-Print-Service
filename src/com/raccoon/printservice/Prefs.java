package com.raccoon.printservice;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Persistence shared by the UI, the print service and discovery.
 *
 * <p>Besides the legacy single-printer keys (host/port/path/name) it stores a
 * JSON list of {@link PrinterEndpoint}s: the manual printer (always present)
 * and every IPP printer discovered on the LAN.</p>
 */
public final class Prefs {

    public static final String FILE = "raccoon_prefs";
    public static final String KEY_HOST = "host";
    public static final String KEY_PORT = "port";
    public static final String KEY_PATH = "path";
    public static final String KEY_NAME = "printer_name";
    public static final String KEY_PRINTERS = "printers_json";
    public static final String KEY_UPDATE_LAST_CHECK = "update_last_check_ms";
    public static final String KEY_PAGE_PARITY = "page_parity";
    public static final String KEY_PRINT_OPTIONS_NOTIFIED = "print_options_notified";

    public static final int PARITY_ALL = 0;
    public static final int PARITY_ODD = 1;
    public static final int PARITY_EVEN = 2;

    public static final String DEFAULT_HOST = "192.168.1.100";
    public static final int DEFAULT_PORT = 631;
    public static final String DEFAULT_PATH = "/ipp/print";
    public static final String DEFAULT_NAME = "Raccoon Printer";

    private Prefs() {
    }

    public static SharedPreferences get(Context context) {
        return context.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    /** Timestamp of the last update check attempt (0 when never checked). */
    public static long getLastUpdateCheck(SharedPreferences prefs) {
        return prefs.getLong(KEY_UPDATE_LAST_CHECK, 0L);
    }

    public static void setLastUpdateCheck(SharedPreferences prefs, long timeMs) {
        prefs.edit().putLong(KEY_UPDATE_LAST_CHECK, timeMs).apply();
    }

    /** Page selection filter: all pages, odd only or even only. */
    public static int getPageParity(SharedPreferences prefs) {
        int value = prefs.getInt(KEY_PAGE_PARITY, PARITY_ALL);
        if (value < PARITY_ALL || value > PARITY_EVEN) {
            return PARITY_ALL;
        }
        return value;
    }

    public static void setPageParity(SharedPreferences prefs, int parity) {
        if (parity < PARITY_ALL || parity > PARITY_EVEN) {
            parity = PARITY_ALL;
        }
        prefs.edit().putInt(KEY_PAGE_PARITY, parity).apply();
    }

    public static boolean isPrintOptionsParityNotified(SharedPreferences prefs) {
        return prefs.getBoolean(KEY_PRINT_OPTIONS_NOTIFIED, false);
    }

    public static void setPrintOptionsParityNotified(SharedPreferences prefs) {
        prefs.edit().putBoolean(KEY_PRINT_OPTIONS_NOTIFIED, true).apply();
    }

    /**
     * True once the user has saved a manual printer (legacy installs also
     * have the host key stored). On a fresh install the placeholder default
     * address is not shown as a configured printer.
     */
    public static boolean isManualConfigured(SharedPreferences prefs) {
        if (!prefs.contains(KEY_HOST)) {
            return false;
        }
        String host = getHost(prefs);
        return host != null && !host.trim().isEmpty();
    }

    // ---------------------------------------------------------------------
    // Legacy single-printer accessors (used as a fallback everywhere)
    // ---------------------------------------------------------------------

    public static String getHost(SharedPreferences prefs) {
        String host = prefs.getString(KEY_HOST, DEFAULT_HOST);
        if (host == null) {
            return "";
        }
        host = normalizeHost(host);
        return host;
    }

    public static int getPort(SharedPreferences prefs) {
        int port = prefs.getInt(KEY_PORT, DEFAULT_PORT);
        if (port < 1 || port > 65535) {
            return DEFAULT_PORT;
        }
        return port;
    }

    public static String getPath(SharedPreferences prefs) {
        String path = prefs.getString(KEY_PATH, DEFAULT_PATH);
        if (path == null || path.trim().isEmpty()) {
            return DEFAULT_PATH;
        }
        path = path.trim();
        if (!path.startsWith("/")) {
            path = "/" + path;
        }
        return path;
    }

    public static String getName(SharedPreferences prefs) {
        String name = prefs.getString(KEY_NAME, DEFAULT_NAME);
        if (name == null || name.trim().isEmpty()) {
            return DEFAULT_NAME;
        }
        return name.trim();
    }

    /** Saves the manual printer in both legacy keys and the endpoint list. */
    public static void save(SharedPreferences prefs, String host, int port, String path, String name) {
        synchronized (Prefs.class) {
            String oldHost = getHost(prefs);
            int oldPort = getPort(prefs);
            String oldPath = getPath(prefs);
            String oldName = getName(prefs);

            prefs.edit()
                    .putString(KEY_HOST, host)
                    .putInt(KEY_PORT, port)
                    .putString(KEY_PATH, path)
                    .putString(KEY_NAME, name)
                    .apply();

            PrinterEndpoint manual = PrinterEndpoint.manual(host, port, path, name);
            PrinterEndpoint old = findEndpoint(getPrintersLocked(prefs), PrinterEndpoint.MANUAL_ID);
            boolean sameAddress = old != null && old.sameAddress(host, port, path);
            if (old != null && sameAddress) {
                // Keep learned capabilities when only the display name changed.
                manual.formats = new ArrayList<>(old.formats);
                manual.urfSupported = new ArrayList<>(old.urfSupported);
                manual.pwgTypes = new ArrayList<>(old.pwgTypes);
                manual.pwgResolutions = new ArrayList<>(old.pwgResolutions);
                manual.sidesSupported = new ArrayList<>(old.sidesSupported);
                manual.mediaSupported = new ArrayList<>(old.mediaSupported);
                manual.colorSupported = old.colorSupported;
                manual.duplexSupported = old.duplexSupported;
                manual.model = old.model;
                manual.location = old.location;
                manual.reachable = old.reachable;
                manual.updatedAt = old.updatedAt;
            } else if (old != null && !sameAddress) {
                manual.reachable = true;
            }
            if (sameAddress && oldName != null && oldName.equals(name)) {
                manual.reachable = old.reachable;
            }
            upsertEndpointLocked(prefs, manual);
        }
    }

    // ---------------------------------------------------------------------
    // Endpoint list
    // ---------------------------------------------------------------------

    /** Manual printer endpoint, always available even on a fresh install. */
    public static PrinterEndpoint getManualPrinter(SharedPreferences prefs) {
        synchronized (Prefs.class) {
            PrinterEndpoint manual = findEndpoint(getPrintersLocked(prefs), PrinterEndpoint.MANUAL_ID);
            if (manual != null) {
                manual.host = getHost(prefs);
                manual.port = getPort(prefs);
                manual.path = getPath(prefs);
                manual.name = getName(prefs);
                manual.source = PrinterEndpoint.SOURCE_MANUAL;
                return manual;
            }
            return PrinterEndpoint.manual(getHost(prefs), getPort(prefs), getPath(prefs), getName(prefs));
        }
    }

    /** All known endpoints: manual first, then discovered printers by name. */
    public static List<PrinterEndpoint> getPrinters(SharedPreferences prefs) {
        synchronized (Prefs.class) {
            List<PrinterEndpoint> all = getPrintersLocked(prefs);
            PrinterEndpoint manual = findEndpoint(all, PrinterEndpoint.MANUAL_ID);
            if (manual == null) {
                manual = PrinterEndpoint.manual(getHost(prefs), getPort(prefs), getPath(prefs), getName(prefs));
                all.add(0, manual);
            } else {
                all.remove(manual);
                all.add(0, manual);
            }
            return all;
        }
    }

    /** Discovered printers only (manual excluded), sorted by name. */
    public static List<PrinterEndpoint> getDiscoveredPrinters(SharedPreferences prefs) {
        List<PrinterEndpoint> result = new ArrayList<>();
        for (PrinterEndpoint ep : getPrinters(prefs)) {
            if (!PrinterEndpoint.MANUAL_ID.equals(ep.id)) {
                result.add(ep);
            }
        }
        Collections.sort(result, new Comparator<PrinterEndpoint>() {
            @Override
            public int compare(PrinterEndpoint a, PrinterEndpoint b) {
                String na = a.name == null ? "" : a.name;
                String nb = b.name == null ? "" : b.name;
                return na.compareToIgnoreCase(nb);
            }
        });
        return result;
    }

    /** Looks up a printer by its local id; returns null when unknown. */
    public static PrinterEndpoint findById(SharedPreferences prefs, String localId) {
        if (localId == null || localId.isEmpty()) {
            return null;
        }
        synchronized (Prefs.class) {
            PrinterEndpoint ep = findEndpoint(getPrintersLocked(prefs), localId);
            if (ep != null && PrinterEndpoint.MANUAL_ID.equals(ep.id)) {
                ep.host = getHost(prefs);
                ep.port = getPort(prefs);
                ep.path = getPath(prefs);
                ep.name = getName(prefs);
            }
            return ep;
        }
    }

    /**
     * Looks up a printer by the local part of an Android {@code PrinterId}.
     * Returns the manual printer when the id is null/unknown.
     */
    public static PrinterEndpoint findPrinter(SharedPreferences prefs, String localId) {
        synchronized (Prefs.class) {
            List<PrinterEndpoint> all = getPrintersLocked(prefs);
            if (localId != null && !localId.isEmpty()) {
                PrinterEndpoint ep = findEndpoint(all, localId);
                if (ep != null) {
                    return ep;
                }
            }
            PrinterEndpoint manual = findEndpoint(all, PrinterEndpoint.MANUAL_ID);
            if (manual == null) {
                manual = PrinterEndpoint.manual(getHost(prefs), getPort(prefs), getPath(prefs), getName(prefs));
            } else {
                manual.host = getHost(prefs);
                manual.port = getPort(prefs);
                manual.path = getPath(prefs);
                manual.name = getName(prefs);
            }
            return manual;
        }
    }

    /** Inserts or replaces an endpoint; manual capabilities are stored too. */
    public static void upsertPrinter(SharedPreferences prefs, PrinterEndpoint endpoint) {
        if (endpoint == null || endpoint.id == null || endpoint.id.isEmpty()) {
            return;
        }
        synchronized (Prefs.class) {
            upsertEndpointLocked(prefs, endpoint);
        }
    }

    /** Saves capabilities learned via IPP for the endpoint with this id. */
    public static void updatePrinter(SharedPreferences prefs, PrinterEndpoint endpoint) {
        if (endpoint == null) {
            return;
        }
        endpoint.updatedAt = System.currentTimeMillis();
        upsertPrinter(prefs, endpoint);
    }

    public static void removePrinter(SharedPreferences prefs, String id) {
        if (id == null || PrinterEndpoint.MANUAL_ID.equals(id)) {
            return;
        }
        synchronized (Prefs.class) {
            List<PrinterEndpoint> all = getPrintersLocked(prefs);
            for (int i = all.size() - 1; i >= 0; i--) {
                if (id.equals(all.get(i).id)) {
                    all.remove(i);
                }
            }
            savePrintersLocked(prefs, all);
        }
    }

    // ---------------------------------------------------------------------
    // Internals
    // ---------------------------------------------------------------------

    private static PrinterEndpoint findEndpoint(List<PrinterEndpoint> list, String id) {
        if (list == null || id == null) {
            return null;
        }
        for (PrinterEndpoint ep : list) {
            if (id.equals(ep.id)) {
                return ep;
            }
        }
        return null;
    }

    private static void upsertEndpointLocked(SharedPreferences prefs, PrinterEndpoint endpoint) {
        List<PrinterEndpoint> all = getPrintersLocked(prefs);
        boolean replaced = false;
        for (int i = 0; i < all.size(); i++) {
            if (endpoint.id.equals(all.get(i).id)) {
                all.set(i, endpoint);
                replaced = true;
                break;
            }
        }
        if (!replaced) {
            // Same address learned through a different discovery path: replace it.
            if (!PrinterEndpoint.MANUAL_ID.equals(endpoint.id)) {
                for (int i = all.size() - 1; i >= 0; i--) {
                    PrinterEndpoint old = all.get(i);
                    if (!PrinterEndpoint.MANUAL_ID.equals(old.id)
                            && old.sameAddress(endpoint.host, endpoint.port, endpoint.path)) {
                        all.remove(i);
                    }
                }
            }
            all.add(endpoint);
        }
        // Keep the cache bounded: manual + 40 most recent discovered printers.
        if (all.size() > 41) {
            List<PrinterEndpoint> discovered = new ArrayList<>();
            for (PrinterEndpoint ep : all) {
                if (!PrinterEndpoint.MANUAL_ID.equals(ep.id)) {
                    discovered.add(ep);
                }
            }
            Collections.sort(discovered, new Comparator<PrinterEndpoint>() {
                @Override
                public int compare(PrinterEndpoint a, PrinterEndpoint b) {
                    return Long.compare(b.updatedAt, a.updatedAt);
                }
            });
            List<PrinterEndpoint> trimmed = new ArrayList<>();
            for (PrinterEndpoint ep : all) {
                if (PrinterEndpoint.MANUAL_ID.equals(ep.id)) {
                    trimmed.add(ep);
                }
            }
            for (int i = 0; i < Math.min(40, discovered.size()); i++) {
                trimmed.add(discovered.get(i));
            }
            all = trimmed;
        }
        savePrintersLocked(prefs, all);
    }

    private static List<PrinterEndpoint> getPrintersLocked(SharedPreferences prefs) {
        List<PrinterEndpoint> list = new ArrayList<>();
        String json = prefs.getString(KEY_PRINTERS, null);
        if (json != null && !json.isEmpty()) {
            try {
                JSONArray arr = new JSONArray(json);
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o != null) {
                        PrinterEndpoint ep = PrinterEndpoint.fromJson(o);
                        if (ep.host != null && !ep.host.isEmpty()) {
                            list.add(ep);
                        }
                    }
                }
            } catch (JSONException ignored) {
                // Corrupted cache -> start from the legacy single-printer keys.
            }
        }
        return list;
    }

    private static void savePrintersLocked(SharedPreferences prefs, List<PrinterEndpoint> list) {
        JSONArray arr = new JSONArray();
        for (PrinterEndpoint ep : list) {
            try {
                arr.put(ep.toJson());
            } catch (JSONException ignored) {
            }
        }
        prefs.edit().putString(KEY_PRINTERS, arr.toString()).apply();
    }

    /**
     * Accepts what people usually paste: "192.168.1.100", "http://192.168.1.100:631/ipp/print",
     * "192.168.1.100/ipp/print" etc. and reduces it to a bare host name / IP address.
     */
    public static String normalizeHost(String input) {
        String host = input == null ? "" : input.trim();
        int scheme = host.indexOf("://");
        if (scheme >= 0) {
            host = host.substring(scheme + 3);
        }
        int slash = host.indexOf('/');
        if (slash >= 0) {
            host = host.substring(0, slash);
        }
        if (host.startsWith("[")) {
            int end = host.indexOf(']');
            if (end > 0) {
                host = host.substring(1, end);
            }
        } else {
            int colon = host.indexOf(':');
            if (colon > 0 && host.indexOf(':', colon + 1) < 0) {
                host = host.substring(0, colon);
            }
        }
        return host.trim();
    }

    /** Returns "host:port", wrapping IPv6 literals in brackets when necessary. */
    public static String authority(String host, int port) {
        String h = host == null ? "" : host.trim();
        if (h.contains(":") && !h.startsWith("[")) {
            h = "[" + h + "]";
        }
        return h + ":" + port;
    }
}
