package com.fujimonitor.app;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.RouteInfo;
import android.os.Build;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.ByteBuffer;
import java.util.Locale;

/** Local route checks only. No SSID, DNS, process binding or camera probes. */
final class CameraWifi {
    private static final InetAddress CAMERA = cameraAddress();
    final long handle;
    final String status;

    private CameraWifi(long handle, String status) {
        this.handle = handle;
        this.status = status;
    }

    private static InetAddress cameraAddress() {
        try {
            return InetAddress.getByAddress(new byte[]{(byte) 192, (byte) 168, 0, 1});
        } catch (UnknownHostException impossible) {
            throw new AssertionError(impossible);
        }
    }

    @SuppressWarnings("deprecation") // Enumerate non-default Wi-Fi without requesting Internet.
    static CameraWifi find(Context app) {
        boolean wifi = false;
        try {
            ConnectivityManager cm = app.getSystemService(ConnectivityManager.class);
            long selected = 0;
            for (Network n : cm.getAllNetworks()) {
                NetworkCapabilities caps = cm.getNetworkCapabilities(n);
                if (caps == null || !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                        || caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                        || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) continue;
                wifi = true;
                LinkProperties lp = cm.getLinkProperties(n);
                if (lp == null || !matches(lp) || n.getNetworkHandle() == 0) continue;
                if (selected != 0) return new CameraWifi(0, "Несколько подходящих сетей. Оставьте только Wi-Fi камеры.");
                selected = n.getNetworkHandle();
            }
            if (selected != 0) return new CameraWifi(selected, "Wi-Fi: шлюз и маршрут подходят. Убедитесь, что это сеть X-A5.");
        } catch (RuntimeException unavailable) {
            return new CameraWifi(0, "Не удалось проверить Wi-Fi. Проверьте подключение.");
        }
        return new CameraWifi(0, wifi ? "Wi-Fi: нет подходящего шлюза или маршрута к камере."
                : "Wi-Fi камеры не найден. Подключитесь вручную.");
    }

    private static boolean matches(LinkProperties lp) {
        String iface = lp.getInterfaceName();
        if (iface == null || iface.isEmpty()) return false;
        String name = iface.toLowerCase(Locale.ROOT);
        if (name.startsWith("tun") || name.startsWith("tap") || name.startsWith("ppp")
                || name.startsWith("wg") || name.startsWith("ipsec") || name.startsWith("dummy")) return false;

        boolean sameSubnet = false;
        for (LinkAddress address : lp.getLinkAddresses()) {
            InetAddress ip = address.getAddress();
            if (CAMERA.equals(ip)) return false;
            int prefix = address.getPrefixLength();
            if (ip instanceof Inet4Address && prefix > 0 && prefix <= 32) {
                int delta = ByteBuffer.wrap(ip.getAddress()).getInt() ^ ByteBuffer.wrap(CAMERA.getAddress()).getInt();
                if ((delta >>> (32 - prefix)) == 0) sameSubnet = true;
            }
        }
        if (!sameSubnet) return false;

        boolean gateway = false, direct = false;
        for (RouteInfo route : lp.getRoutes()) {
            if (!iface.equals(route.getInterface())) continue;
            if (route.isDefaultRoute() && route.getGateway() instanceof Inet4Address) {
                if (!CAMERA.equals(route.getGateway())) return false;
                gateway = true;
            } else if (route.matches(CAMERA)) {
                if (Build.VERSION.SDK_INT >= 33 && route.getType() != RouteInfo.RTN_UNICAST) return false;
                if (route.getGateway() != null && !route.getGateway().isAnyLocalAddress()) return false;
                direct = true;
            }
        }
        return gateway && direct;
    }
}
