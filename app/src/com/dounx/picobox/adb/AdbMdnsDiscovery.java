// SPDX-License-Identifier: GPL-2.0-only
package com.dounx.picobox.adb;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Handler;
import android.os.Looper;

import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executor;

/**
 * Passively discovers this headset's own Wireless Debugging mDNS ports
 * ({@code _adb-tls-pairing._tcp} and {@code _adb-tls-connect._tcp}) using
 * Android 14+ {@link NsdManager#registerServiceInfoCallback}.
 *
 * <p>Strictly filters discovered hosts against local {@link NetworkInterface}
 * addresses so another Android device on the same Wi-Fi network can never
 * hijack our pairing or connect target.</p>
 */
public final class AdbMdnsDiscovery {

    public static final String TYPE_PAIRING = "_adb-tls-pairing._tcp";
    public static final String TYPE_CONNECT = "_adb-tls-connect._tcp";

    public interface Listener {
        void onPortsChanged(int pairingPort, int connectPort);
    }

    private final NsdManager nsd;
    private final Listener listener;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Executor mainExecutor = mainHandler::post;

    private final Map<String, NsdManager.ServiceInfoCallback> activeCallbacks = new HashMap<>();
    private final Map<String, Integer> pairingServices = new LinkedHashMap<>();
    private final Map<String, Integer> connectServices = new LinkedHashMap<>();

    private NsdManager.DiscoveryListener pairingDiscovery;
    private NsdManager.DiscoveryListener connectDiscovery;
    private boolean started = false;
    private volatile int lastPairingPort = 0;
    private volatile int lastConnectPort = 0;

    public AdbMdnsDiscovery(Context ctx, Listener listener) {
        this.nsd = (NsdManager) ctx.getApplicationContext().getSystemService(Context.NSD_SERVICE);
        this.listener = listener;
    }

    public int getPairingPort() {
        return lastPairingPort;
    }

    public int getConnectPort() {
        return lastConnectPort;
    }

    public void start() {
        if (started || nsd == null) {
            return;
        }
        started = true;
        pairingDiscovery = createDiscoveryListener(true);
        connectDiscovery = createDiscoveryListener(false);
        try {
            nsd.discoverServices(TYPE_PAIRING, NsdManager.PROTOCOL_DNS_SD, pairingDiscovery);
        } catch (Exception ignored) {
        }
        try {
            nsd.discoverServices(TYPE_CONNECT, NsdManager.PROTOCOL_DNS_SD, connectDiscovery);
        } catch (Exception ignored) {
        }
    }

    public void stop() {
        if (!started || nsd == null) {
            return;
        }
        started = false;
        if (pairingDiscovery != null) {
            try {
                nsd.stopServiceDiscovery(pairingDiscovery);
            } catch (Exception ignored) {
            }
            pairingDiscovery = null;
        }
        if (connectDiscovery != null) {
            try {
                nsd.stopServiceDiscovery(connectDiscovery);
            } catch (Exception ignored) {
            }
            connectDiscovery = null;
        }
        for (NsdManager.ServiceInfoCallback cb : activeCallbacks.values()) {
            try {
                nsd.unregisterServiceInfoCallback(cb);
            } catch (Exception ignored) {
            }
        }
        activeCallbacks.clear();
        pairingServices.clear();
        connectServices.clear();
        lastPairingPort = 0;
        lastConnectPort = 0;
    }

    private NsdManager.DiscoveryListener createDiscoveryListener(final boolean isPairing) {
        return new NsdManager.DiscoveryListener() {
            @Override
            public void onStartDiscoveryFailed(String serviceType, int errorCode) {
            }

            @Override
            public void onStopDiscoveryFailed(String serviceType, int errorCode) {
            }

            @Override
            public void onDiscoveryStarted(String serviceType) {
            }

            @Override
            public void onDiscoveryStopped(String serviceType) {
            }

            @Override
            public void onServiceFound(NsdServiceInfo serviceInfo) {
                mainHandler.post(() -> trackService(serviceInfo, isPairing));
            }

            @Override
            public void onServiceLost(NsdServiceInfo serviceInfo) {
                mainHandler.post(() -> untrackService(serviceInfo.getServiceName(), isPairing));
            }
        };
    }

    private void trackService(NsdServiceInfo info, boolean isPairing) {
        if (!started || nsd == null || info.getServiceName() == null) {
            return;
        }
        final String key = (isPairing ? "P:" : "C:") + info.getServiceName();
        if (activeCallbacks.containsKey(key)) {
            return;
        }
        NsdManager.ServiceInfoCallback cb = new NsdManager.ServiceInfoCallback() {
            @Override
            public void onServiceInfoCallbackRegistrationFailed(int errorCode) {
                activeCallbacks.remove(key);
            }

            @Override
            public void onServiceUpdated(NsdServiceInfo resolved) {
                if (!started) {
                    return;
                }
                int port = resolved.getPort();
                if (port > 0 && isLocalService(resolved)) {
                    (isPairing ? pairingServices : connectServices).put(key, port);
                    publishPorts();
                }
            }

            @Override
            public void onServiceLost() {
                (isPairing ? pairingServices : connectServices).remove(key);
                publishPorts();
            }

            @Override
            public void onServiceInfoCallbackUnregistered() {
            }
        };
        activeCallbacks.put(key, cb);
        try {
            nsd.registerServiceInfoCallback(info, mainExecutor, cb);
        } catch (Exception e) {
            activeCallbacks.remove(key);
        }
    }

    private void untrackService(String serviceName, boolean isPairing) {
        if (serviceName == null) {
            return;
        }
        String key = (isPairing ? "P:" : "C:") + serviceName;
        NsdManager.ServiceInfoCallback cb = activeCallbacks.remove(key);
        if (cb != null && nsd != null) {
            try {
                nsd.unregisterServiceInfoCallback(cb);
            } catch (Exception ignored) {
            }
        }
        (isPairing ? pairingServices : connectServices).remove(key);
        publishPorts();
    }

    private void publishPorts() {
        int pPort = firstPort(pairingServices);
        int cPort = firstPort(connectServices);
        if (pPort != lastPairingPort || cPort != lastConnectPort) {
            lastPairingPort = pPort;
            lastConnectPort = cPort;
            if (listener != null) {
                listener.onPortsChanged(pPort, cPort);
            }
        }
    }

    private static int firstPort(Map<String, Integer> map) {
        int latest = 0;
        for (Integer p : map.values()) {
            if (p != null && p > 0) {
                latest = p;
            }
        }
        return latest;
    }

    private static boolean isLocalService(NsdServiceInfo info) {
        Set<String> localIps = getLocalIpAddresses();
        List<InetAddress> addrs = info.getHostAddresses();
        if (addrs == null || addrs.isEmpty()) {
            return false;
        }
        for (InetAddress a : addrs) {
            if (a != null && (a.isLoopbackAddress() || localIps.contains(normalizeIp(a)))) {
                return true;
            }
        }
        return false;
    }

    private static Set<String> getLocalIpAddresses() {
        Set<String> ips = new HashSet<>();
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                NetworkInterface iface = ifaces.nextElement();
                Enumeration<InetAddress> addrs = iface.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    ips.add(normalizeIp(addrs.nextElement()));
                }
            }
        } catch (Exception ignored) {
        }
        return ips;
    }

    private static String normalizeIp(InetAddress addr) {
        String s = addr.getHostAddress();
        if (s == null) {
            return "";
        }
        int pct = s.indexOf('%');
        return pct > 0 ? s.substring(0, pct) : s;
    }
}
