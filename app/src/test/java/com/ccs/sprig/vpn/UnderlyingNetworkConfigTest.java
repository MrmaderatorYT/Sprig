package com.ccs.sprig.vpn;

import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.IpPrefix;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkInfo;
import android.net.RouteInfo;
import android.net.VpnService;
import android.system.OsConstants;
import com.ccs.sprig.SprigApp;
import com.ccs.sprig.core.net.LatestTaskExecutor;
import java.lang.reflect.Field;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowConnectivityManager;
import org.robolectric.shadows.ShadowNetwork;
import org.robolectric.shadows.ShadowNetworkCapabilities;
import org.robolectric.shadows.ShadowNetworkInfo;
import org.robolectric.util.ReflectionHelpers;
import org.robolectric.util.ReflectionHelpers.ClassParameter;
import static org.junit.Assert.*;

/** Configuration/lifecycle regressions, not a substitute for real Android VPN/browser tests. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=28, application=SprigApp.class)
public class UnderlyingNetworkConfigTest {
    private ConnectivityManager connectivity;
    private ShadowConnectivityManager shadow;

    @Before public void setup() {
        connectivity = SprigApp.get().getSystemService(ConnectivityManager.class);
        shadow = Shadows.shadowOf(connectivity);
        shadow.setActiveNetworkInfo(null);
        shadow.clearAllNetworks();
    }

    @Test public void ipv4OnlyAndLinkLocalDoNotAdvertiseIpv6EvenThroughDns() throws Exception {
        LinkProperties physical = ipv4();
        physical.setDnsServers(Arrays.asList(ip("192.0.2.53"), ip("2001:db8::53")));
        physical.setLinkAddresses(Arrays.asList(link("192.0.2.2/24"), link("fe80::2/64")));
        assertFalse(UnderlyingNetworkConfig.hasUsableIpv6(physical));
        assertIpv4Only(UnderlyingNetworkConfig.from(ShadowNetwork.newInstance(1), physical));
        physical.addRoute(route("::/0", RouteInfo.RTN_UNICAST));
        assertFalse("An IPv6 default route alone does not make a link-local source usable",
                UnderlyingNetworkConfig.hasUsableIpv6(physical));
        assertIpv4Only(UnderlyingNetworkConfig.from(ShadowNetwork.newInstance(1), physical));
    }

    @Test public void usableDualStackAndIpv6OnlyPreserveIpv6CaptureAndDns() throws Exception {
        LinkProperties dual = dualStack();
        UnderlyingNetworkConfig config = UnderlyingNetworkConfig.from(ShadowNetwork.newInstance(1), dual);
        assertTrue(config.ipv6);
        RecordingBuilder builder = record(config);
        assertTrue(builder.addresses.contains("fd89:ca:70::2/128"));
        assertTrue(builder.routes.contains("::/0"));
        assertTrue(builder.dns.stream().anyMatch(s -> s.indexOf(':') >= 0));
        assertEquals(0, builder.allowFamilyCalls);
        LinkProperties ipv6Only = new LinkProperties(); ipv6Only.setInterfaceName("wlan0");
        ipv6Only.setLinkAddresses(Arrays.asList(link("2001:db8::2/64")));
        ipv6Only.addRoute(route("::/0", RouteInfo.RTN_UNICAST));
        ipv6Only.setDnsServers(Arrays.asList(ip("2001:db8::53")));
        assertTrue(UnderlyingNetworkConfig.from(ShadowNetwork.newInstance(1), ipv6Only).ipv6);
        assertTrue(record(UnderlyingNetworkConfig.from(ShadowNetwork.newInstance(1), ipv6Only)).dns
                .stream().allMatch(s -> s.indexOf(':') >= 0));
    }

    @Test public void addressMustBePreferredAndHaveAUnicastDefaultRoute() throws Exception {
        for (int flags : new int[]{OsConstants.IFA_F_TENTATIVE, OsConstants.IFA_F_DADFAILED, OsConstants.IFA_F_DEPRECATED}) {
            LinkProperties physical = dualStack();
            physical.setLinkAddresses(Arrays.asList(link("2001:db8::2/64", flags)));
            assertFalse("Unusable address flags=" + flags, UnderlyingNetworkConfig.hasUsableIpv6(physical));
        }
        LinkProperties noDefault = new LinkProperties(); noDefault.setInterfaceName("wlan0");
        noDefault.setLinkAddresses(Arrays.asList(link("2001:db8::2/64")));
        noDefault.addRoute(route("2001:db8::/64", RouteInfo.RTN_UNICAST));
        assertFalse(UnderlyingNetworkConfig.hasUsableIpv6(noDefault));
        noDefault.addRoute(route("::/0", RouteInfo.RTN_UNREACHABLE));
        assertFalse("An unreachable default is not upstream IPv6 support", UnderlyingNetworkConfig.hasUsableIpv6(noDefault));
    }

    @Test @Config(sdk=30)
    public void nat64PrefixPreservesUsableIpv6FamilyConfigurationAndChangesSignature() throws Exception {
        LinkProperties physical = dualStack();
        physical.setLinkAddresses(Arrays.asList(link("2001:db8::2/64")));
        physical.setNat64Prefix(prefix("64:ff9b::/96"));
        Network network = ShadowNetwork.newInstance(1);
        UnderlyingNetworkConfig first = UnderlyingNetworkConfig.from(network, physical);
        assertTrue(first.ipv6);
        physical.setNat64Prefix(prefix("2001:db8:64::/96"));
        UnderlyingNetworkConfig changed = UnderlyingNetworkConfig.from(network, physical);
        assertTrue(changed.ipv6); assertNotEquals(first.signature, changed.signature);
        LinkProperties prefixWithoutRoute = ipv4(); prefixWithoutRoute.setNat64Prefix(prefix("64:ff9b::/96"));
        assertFalse("A prefix alone is not an IPv6 route", UnderlyingNetworkConfig.hasUsableIpv6(prefixWithoutRoute));
    }

    @Test public void preferredIpv4WifiWinsOverValidatedIpv6Mobile() throws Exception {
        Network wifi = physical(ConnectivityManager.TYPE_WIFI, ipv4(), false);
        physical(ConnectivityManager.TYPE_MOBILE, dualStack(), true);
        shadow.setActiveNetworkInfo(info(ConnectivityManager.TYPE_WIFI));
        UnderlyingNetworkConfig config = UnderlyingNetworkConfig.read(connectivity);
        assertEquals(wifi, config.network); assertFalse(config.ipv6); assertIpv4Only(config);
    }

    @Test public void ambiguousPhysicalFallbackDoesNotInventIpv6AndResolutionChangesSignature() throws Exception {
        physical(ConnectivityManager.TYPE_WIFI, ipv4(), true);
        Network mobile = physical(ConnectivityManager.TYPE_MOBILE, dualStack(), true);
        UnderlyingNetworkConfig absentDefault = UnderlyingNetworkConfig.read(connectivity);
        assertEquals(mobile, absentDefault.network); assertFalse(absentDefault.ipv6); assertIpv4Only(absentDefault);
        Network vpn = ShadowNetwork.newInstance(ConnectivityManager.TYPE_VPN);
        shadow.addNetwork(vpn, info(ConnectivityManager.TYPE_VPN));
        NetworkCapabilities vpnCapabilities = ShadowNetworkCapabilities.newInstance();
        Shadows.shadowOf(vpnCapabilities).addTransportType(NetworkCapabilities.TRANSPORT_VPN);
        Shadows.shadowOf(vpnCapabilities).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
        shadow.setNetworkCapabilities(vpn, vpnCapabilities);
        shadow.setActiveNetworkInfo(info(ConnectivityManager.TYPE_VPN));
        UnderlyingNetworkConfig replacingVpn = UnderlyingNetworkConfig.read(connectivity);
        assertEquals(mobile, replacingVpn.network); assertFalse(replacingVpn.ipv6);
        shadow.setActiveNetworkInfo(info(ConnectivityManager.TYPE_MOBILE));
        UnderlyingNetworkConfig resolved = UnderlyingNetworkConfig.read(connectivity);
        assertTrue(resolved.ipv6);
        assertNotEquals("The chosen link is unchanged, but actual family availability changed",
                replacingVpn.signature, resolved.signature);
    }

    @Test public void ipv6RouteGainAndLossOnSameNetworkRebuildOnceAndNeverRestartAfterStop() throws Exception {
        Network wifi = physical(ConnectivityManager.TYPE_WIFI, ipv4(), true);
        shadow.setActiveNetworkInfo(info(ConnectivityManager.TYPE_WIFI));
        ServiceController<CaptureVpnService> controller = Robolectric.buildService(CaptureVpnService.class).create();
        CaptureVpnService service = controller.get();
        List<Boolean> createdFamilies = new CopyOnWriteArrayList<>(); AtomicInteger closes = new AtomicInteger();
        service.setCaptureFactory((command,listener) -> {
            createdFamilies.add(UnderlyingNetworkConfig.read(connectivity).ipv6);
            return new CaptureVpnService.CaptureHandle() {
                public void start() {} public void close() { closes.incrementAndGet(); }
                public long bytesUp() { return 0; } public long bytesDown() { return 0; }
            };
        });
        try {
            service.onStartCommand(new Intent(service, CaptureVpnService.class).setAction(CaptureVpnService.ACTION_START), 0, 1);
            await(() -> CaptureVpnService.isRunning() && createdFamilies.size() == 1);
            assertEquals(Boolean.FALSE, createdFamilies.get(0));
            LinkProperties ipv6 = dualStack(); changed(wifi, ipv6);
            await(() -> CaptureVpnService.isRunning() && createdFamilies.size() == 2);
            assertEquals(Boolean.TRUE, createdFamilies.get(1)); assertEquals(1, closes.get());
            changed(wifi, ipv6); drain(service); assertEquals(2, createdFamilies.size());
            changed(wifi, ipv4()); await(() -> CaptureVpnService.isRunning() && createdFamilies.size() == 3);
            assertEquals(Boolean.FALSE, createdFamilies.get(2)); assertEquals(2, closes.get());
            service.onStartCommand(new Intent(service, CaptureVpnService.class).setAction(CaptureVpnService.ACTION_STOP), 0, 2);
            await(() -> !CaptureVpnService.isRunning());
            changed(wifi, ipv6); drain(service); assertEquals(3, createdFamilies.size());
        } finally {
            controller.destroy(); assertTrue(executor(service).awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    private void changed(Network network, LinkProperties properties) {
        shadow.setLinkProperties(network, properties);
        for (ConnectivityManager.NetworkCallback callback : new ArrayList<>(shadow.getNetworkCallbacks()))
            callback.onLinkPropertiesChanged(network, properties);
    }
    private Network physical(int type, LinkProperties properties, boolean validated) {
        Network network = ShadowNetwork.newInstance(type); shadow.addNetwork(network, info(type));
        NetworkCapabilities capabilities = ShadowNetworkCapabilities.newInstance();
        Shadows.shadowOf(capabilities).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
        Shadows.shadowOf(capabilities).addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN);
        if (validated) Shadows.shadowOf(capabilities).addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
        shadow.setNetworkCapabilities(network, capabilities); shadow.setLinkProperties(network, properties); return network;
    }
    private static NetworkInfo info(int type) {
        return ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED, type, 0, true, true);
    }
    private static LinkProperties ipv4() throws Exception {
        LinkProperties properties = new LinkProperties(); properties.setInterfaceName("wlan0");
        properties.setLinkAddresses(Arrays.asList(link("192.0.2.2/24"), link("fe80::2/64")));
        properties.addRoute(route("0.0.0.0/0", RouteInfo.RTN_UNICAST));
        properties.setDnsServers(Arrays.asList(ip("192.0.2.53"))); return properties;
    }
    private static LinkProperties dualStack() throws Exception {
        LinkProperties properties = ipv4();
        properties.setLinkAddresses(Arrays.asList(link("192.0.2.2/24"), link("fe80::2/64"), link("2001:db8::2/64")));
        properties.addRoute(route("::/0", RouteInfo.RTN_UNICAST));
        properties.setDnsServers(Arrays.asList(ip("192.0.2.53"), ip("2001:db8::53"))); return properties;
    }
    private static InetAddress ip(String value) throws Exception { return InetAddress.getByName(value); }
    private static LinkAddress link(String value) throws Exception {
        return link(value, 0);
    }
    private static LinkAddress link(String value, int flags) throws Exception {
        int slash = value.indexOf('/');
        return ReflectionHelpers.callConstructor(LinkAddress.class,
                ClassParameter.from(InetAddress.class, ip(value.substring(0, slash))),
                ClassParameter.from(int.class, Integer.parseInt(value.substring(slash + 1))),
                ClassParameter.from(int.class, flags), ClassParameter.from(int.class, OsConstants.RT_SCOPE_UNIVERSE));
    }
    private static IpPrefix prefix(String value) throws Exception {
        int slash = value.indexOf('/');
        return new IpPrefix(ip(value.substring(0, slash)), Integer.parseInt(value.substring(slash + 1)));
    }
    private static RouteInfo route(String value, int type) throws Exception {
        return ReflectionHelpers.callConstructor(RouteInfo.class, ClassParameter.from(IpPrefix.class, prefix(value)),
                ClassParameter.from(InetAddress.class, ip(value.indexOf(':') >= 0 ? "::" : "0.0.0.0")),
                ClassParameter.from(String.class, "wlan0"), ClassParameter.from(int.class, type));
    }
    private static RecordingBuilder record(UnderlyingNetworkConfig config) {
        ServiceController<VpnService> controller = Robolectric.buildService(VpnService.class).create();
        try {
            RecordingBuilder builder = new RecordingBuilder(controller.get()); config.configure(builder); return builder;
        } finally { controller.destroy(); }
    }
    private static void assertIpv4Only(UnderlyingNetworkConfig config) {
        RecordingBuilder builder = record(config);
        assertEquals(Arrays.asList("10.89.0.2/32"), builder.addresses);
        assertEquals(Arrays.asList("0.0.0.0/0"), builder.routes);
        assertTrue(builder.dns.stream().noneMatch(s -> s.indexOf(':') >= 0));
        assertFalse(builder.dns.isEmpty()); assertEquals(0, builder.allowFamilyCalls);
    }
    private static class RecordingBuilder extends VpnService.Builder {
        final List<String> addresses = new ArrayList<>(), routes = new ArrayList<>(), dns = new ArrayList<>();
        int allowFamilyCalls;
        RecordingBuilder(VpnService service) { service.super(); }
        @Override public RecordingBuilder addAddress(String address, int prefix) { addresses.add(address + "/" + prefix); return this; }
        @Override public RecordingBuilder addRoute(String address, int prefix) { routes.add(address + "/" + prefix); return this; }
        @Override public RecordingBuilder addDnsServer(String address) { dns.add(address); return this; }
        @Override public RecordingBuilder addDnsServer(InetAddress address) { dns.add(address.getHostAddress()); return this; }
        @Override public RecordingBuilder allowFamily(int family) { allowFamilyCalls++; return this; }
    }
    private static LatestTaskExecutor executor(CaptureVpnService service) throws Exception {
        Field field = CaptureVpnService.class.getDeclaredField("lifecycle"); field.setAccessible(true); return (LatestTaskExecutor)field.get(service);
    }
    private static void drain(CaptureVpnService service) throws Exception {
        CountDownLatch done = new CountDownLatch(1); assertTrue(executor(service).executeLatest(done::countDown)); assertTrue(done.await(3, TimeUnit.SECONDS));
    }
    private static void await(BooleanSupplier condition) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean() && System.nanoTime() < end) Thread.sleep(5);
        assertTrue("Lifecycle condition must complete", condition.getAsBoolean());
    }
}
