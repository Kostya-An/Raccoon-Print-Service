package com.raccoon.printservice;

import android.content.Context;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

/**
 * Fallback LAN scanner: probes TCP port 631 on the local /24 subnet and asks
 * every open host for IPP printer attributes.  Finds printers that do not
 * advertise themselves over mDNS/DNS-SD.
 */
public final class NetworkPrinterScanner {

    private static final int IPP_PORT = 631;
    private static final String[] IPP_PATHS = {"/ipp/print", "/ipp/", "/ipp", "/"};

    private NetworkPrinterScanner() {
    }

    /** Blocking scan; call from a background thread. */
    public static List<PrinterEndpoint> scan(Context context) {
        List<String> prefixes = localSubnetPrefixes();
        if (prefixes.isEmpty()) {
            return Collections.emptyList();
        }
        Set<String> selfAddresses = localIPv4Addresses();
        final List<String> candidates = new ArrayList<>();
        for (String prefix : prefixes) {
            for (int last = 1; last <= 254; last++) {
                String ip = prefix + "." + last;
                if (!selfAddresses.contains(ip)) {
                    candidates.add(ip);
                }
            }
        }

        List<String> openHosts = new ArrayList<>();
        ExecutorService probePool = Executors.newFixedThreadPool(32, daemonFactory("RaccoonLanProbe"));
        try {
            List<Future<String>> futures = new ArrayList<>();
            for (final String host : candidates) {
                futures.add(probePool.submit(new Callable<String>() {
                    @Override
                    public String call() {
                        return isTcpOpen(host, IPP_PORT, 300) ? host : null;
                    }
                }));
            }
            for (Future<String> f : futures) {
                try {
                    String host = f.get(2, TimeUnit.SECONDS);
                    if (host != null) {
                        openHosts.add(host);
                    }
                } catch (Exception ignored) {
                    f.cancel(true);
                }
            }
        } finally {
            probePool.shutdownNow();
        }

        if (openHosts.isEmpty()) {
            return Collections.emptyList();
        }

        List<PrinterEndpoint> found = new ArrayList<>();
        ExecutorService ippPool = Executors.newFixedThreadPool(Math.min(4, openHosts.size()),
                daemonFactory("RaccoonLanIpp"));
        try {
            List<Future<PrinterEndpoint>> futures = new ArrayList<>();
            for (final String host : openHosts) {
                futures.add(ippPool.submit(new Callable<PrinterEndpoint>() {
                    @Override
                    public PrinterEndpoint call() {
                        return identifyPrinter(host);
                    }
                }));
            }
            for (Future<PrinterEndpoint> f : futures) {
                try {
                    PrinterEndpoint ep = f.get(15, TimeUnit.SECONDS);
                    if (ep != null) {
                        found.add(ep);
                    }
                } catch (Exception ignored) {
                    f.cancel(true);
                }
            }
        } finally {
            ippPool.shutdownNow();
        }
        return found;
    }

    private static PrinterEndpoint identifyPrinter(String host) {
        for (String path : IPP_PATHS) {
            IppClient.PrinterStatus status =
                    IppClient.getPrinterStatus(host, IPP_PORT, path, 1500, 3500);
            if (status.ok) {
                PrinterEndpoint ep = new PrinterEndpoint();
                ep.host = host;
                ep.port = IPP_PORT;
                ep.path = path;
                ep.id = PrinterEndpoint.networkId(host, IPP_PORT, path);
                ep.source = PrinterEndpoint.SOURCE_SCAN;
                ep.applyStatus(status);
                ep.name = ep.model != null && !ep.model.trim().isEmpty()
                        ? ep.model.trim()
                        : ("Принтер " + host);
                if (ep.location != null && !ep.location.trim().isEmpty()
                        && !ep.name.contains(ep.location)) {
                    // Location stays in metadata; name remains concise.
                }
                ep.reachable = true;
                ep.updatedAt = System.currentTimeMillis();
                return ep;
            }
        }
        return null;
    }

    private static boolean isTcpOpen(String host, int port, int timeoutMs) {
        Socket socket = new Socket();
        try {
            socket.connect(new InetSocketAddress(host, port), timeoutMs);
            return true;
        } catch (IOException e) {
            return false;
        } finally {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static Set<String> localIPv4Addresses() {
        Set<String> result = new LinkedHashSet<>();
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces != null && interfaces.hasMoreElements()) {
                NetworkInterface nif = interfaces.nextElement();
                try {
                    if (!nif.isUp() || nif.isLoopback()) {
                        continue;
                    }
                } catch (IOException e) {
                    continue;
                }
                Enumeration<InetAddress> addresses = nif.getInetAddresses();
                while (addresses.hasMoreElements()) {
                    InetAddress addr = addresses.nextElement();
                    if (addr instanceof Inet4Address) {
                        result.add(addr.getHostAddress());
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return result;
    }

    private static List<String> localSubnetPrefixes() {
        Set<String> prefixes = new LinkedHashSet<>();
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces != null && interfaces.hasMoreElements()) {
                NetworkInterface nif = interfaces.nextElement();
                try {
                    if (!nif.isUp() || nif.isLoopback()) {
                        continue;
                    }
                } catch (IOException e) {
                    continue;
                }
                Enumeration<InetAddress> addresses = nif.getInetAddresses();
                while (addresses.hasMoreElements()) {
                    InetAddress addr = addresses.nextElement();
                    if (!(addr instanceof Inet4Address)) {
                        continue;
                    }
                    if (!addr.isSiteLocalAddress()) {
                        continue;
                    }
                    byte[] b = addr.getAddress();
                    String prefix = (b[0] & 0xFF) + "." + (b[1] & 0xFF) + "." + (b[2] & 0xFF);
                    prefixes.add(prefix);
                }
            }
        } catch (Exception ignored) {
        }
        return new ArrayList<>(prefixes);
    }

    private static ThreadFactory daemonFactory(final String name) {
        return new ThreadFactory() {
            private int index;

            @Override
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, name + "-" + (++index));
                t.setDaemon(true);
                return t;
            }
        };
    }
}
