package com.ccs.sprig.vpn;

import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.RouteInfo;
import android.net.VpnService;
import android.os.Build;
import android.system.OsConstants;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Physical link snapshot: advertising an IP family must match the protected upstream route. */
final class UnderlyingNetworkConfig {
    final Network network;
    final boolean ipv6;
    final String signature;
    private final Set<InetAddress> dns;

    private UnderlyingNetworkConfig(Network network, LinkProperties properties, boolean physicalRouteKnown) {
        this.network = network;
        ipv6 = physicalRouteKnown && hasUsableIpv6(properties);
        dns = new LinkedHashSet<>();
        if (properties != null) for (InetAddress server : properties.getDnsServers()) {
            // addDnsServer also enables that family in Android's VPN config.
            if (ipv6 || !(server instanceof Inet6Address)) dns.add(server);
        }
        signature = network == null ? "" : fingerprint(network, properties) + ":ipv6=" + ipv6;
    }

    static UnderlyingNetworkConfig read(ConnectivityManager connectivity) {
        if (connectivity == null) return new UnderlyingNetworkConfig(null, null, false);
        Network preferred = connectivity.getActiveNetwork();
        List<Network> candidates = new ArrayList<>();
        for (Network network : connectivity.getAllNetworks())
            if (isPhysicalInternet(connectivity.getNetworkCapabilities(network))) candidates.add(network);
        candidates.sort(Comparator.comparingInt((Network network) -> network.equals(preferred) ? 0
                : validated(connectivity.getNetworkCapabilities(network)) ? 1 : 2)
                .thenComparingLong(Network::getNetworkHandle));
        Network chosen = candidates.isEmpty() ? null : candidates.get(0);
        // Sprig excludes its own UID, so its active physical default is normally known.
        // While replacing another VPN, sorted candidates do not prove protected sockets'
        // actual default route. With several candidates, do not invent IPv6 reachability.
        boolean routeKnown = chosen != null && (chosen.equals(preferred) || candidates.size() == 1);
        return new UnderlyingNetworkConfig(chosen, chosen == null ? null : connectivity.getLinkProperties(chosen), routeKnown);
    }

    static UnderlyingNetworkConfig from(Network network, LinkProperties properties) {
        return new UnderlyingNetworkConfig(network, properties, true);
    }

    void configure(VpnService.Builder builder) {
        builder.addAddress("10.89.0.2", 32).addRoute("0.0.0.0", 0);
        if (ipv6) builder.addAddress("fd89:ca:70::2", 128).addRoute("::", 0);
        // Do not call allowFamily: absent IPv6 must remain blocked rather than bypass the VPN.
        if (dns.isEmpty()) builder.addDnsServer("1.1.1.1").addDnsServer("9.9.9.9");
        else for (InetAddress server : dns) builder.addDnsServer(server);
    }

    static boolean hasUsableIpv6(LinkProperties properties) {
        if (properties == null) return false;
        boolean addressAvailable = false;
        for (LinkAddress link : properties.getLinkAddresses()) {
            InetAddress address = link.getAddress();
            int invalid = OsConstants.IFA_F_TENTATIVE | OsConstants.IFA_F_DADFAILED | OsConstants.IFA_F_DEPRECATED;
            if (address instanceof Inet6Address && !address.isAnyLocalAddress() && !address.isLoopbackAddress()
                    && !address.isLinkLocalAddress() && !address.isMulticastAddress()
                    && link.getScope() == OsConstants.RT_SCOPE_UNIVERSE && (link.getFlags() & invalid) == 0) {
                addressAvailable = true; break;
            }
        }
        if (!addressAvailable) return false;
        for (RouteInfo route : properties.getRoutes())
            // isDefaultRoute includes the unicast type check, including on API26.
            if (route.isDefaultRoute() && route.getDestination().getAddress() instanceof Inet6Address) return true;
        return false;
    }

    private static boolean isPhysicalInternet(NetworkCapabilities capabilities) {
        return capabilities != null && !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
    }
    private static boolean validated(NetworkCapabilities capabilities) {
        return capabilities != null && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
    }

    private static String fingerprint(Network network, LinkProperties properties) {
        if (network == null) return "";
        List<String> details = new ArrayList<>();
        if (properties != null) {
            for (InetAddress server : properties.getDnsServers()) details.add("dns=" + server.getHostAddress());
            for (LinkAddress link : properties.getLinkAddresses())
                details.add("address=" + link.getAddress().getHostAddress() + "/" + link.getPrefixLength()
                        + ":" + link.getFlags() + ":" + link.getScope());
            for (RouteInfo route : properties.getRoutes()) details.add("route=" + route);
            if (Build.VERSION.SDK_INT >= 30) details.add("nat64=" + properties.getNat64Prefix());
        }
        Collections.sort(details);
        return network.getNetworkHandle() + ":" + (properties == null ? "" : properties.getInterfaceName()) + ":" + details;
    }
}
