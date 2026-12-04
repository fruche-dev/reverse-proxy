package dev.fruche.reverseproxy;

import org.junit.jupiter.api.Test;

import java.net.URI;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RouteTest {

    private static ProxyConfig.Route config(String prefix, String target, boolean strip) {
        return new ProxyConfig.Route() {
            public String prefix() { return prefix; }
            public String target() { return target; }
            public boolean stripPrefix() { return strip; }
        };
    }

    @Test
    void parsesTarget() {
        Route route = Route.of(config("/api/", "https://backend/base/", true));
        assertEquals("/api", route.prefix());
        assertEquals("backend", route.host());
        assertEquals(443, route.port());
        assertEquals("/base", route.basePath());
        assertTrue(route.ssl());
    }

    @Test
    void matchesOnPathSegments() {
        Route route = Route.of(config("/api", "http://b:8080", false));
        assertTrue(route.matches("/api"));
        assertTrue(route.matches("/api/users"));
        assertFalse(route.matches("/apiary"));
        assertTrue(Route.of(config("/", "http://b", false)).matches("/anything"));
    }

    @Test
    void mapsPathsBothWays() {
        Route stripped = Route.of(config("/api", "http://b/base", true));
        assertEquals("/base/users", stripped.upstreamPath("/api/users"));
        assertEquals("/base", stripped.upstreamPath("/api"));
        assertEquals("/api/users", stripped.clientPath("/base/users"));
        assertNull(stripped.clientPath("/other"));

        Route kept = Route.of(config("/api", "http://b", false));
        assertEquals("/api/users", kept.upstreamPath("/api/users"));
        assertEquals("/api/users", kept.clientPath("/api/users"));

        Route root = Route.of(config("/", "http://b", true));
        assertEquals("/x", root.upstreamPath("/x"));
    }

    @Test
    void recognisesUpstreamUris() {
        Route route = Route.of(config("/", "http://backend:80", false));
        assertTrue(route.isUpstream(URI.create("http://BACKEND/x")));
        assertFalse(route.isUpstream(URI.create("https://backend/x")));
        assertFalse(route.isUpstream(URI.create("http://other/x")));
    }

    @Test
    void rejectsInvalidTargets() {
        assertThrows(IllegalArgumentException.class, () -> Route.of(config("/", "ftp://b", false)));
        assertThrows(IllegalArgumentException.class, () -> Route.of(config("/", "http://b?q=1", false)));
        assertThrows(IllegalArgumentException.class, () -> Route.of(config("/", "not a url", false)));
        assertThrows(IllegalArgumentException.class, () -> Route.of(config("api", "http://b", false)));
    }

    @Test
    void longestPrefixWins() {
        ProxyConfig proxyConfig = new FakeConfig(List.of(
                config("/", "http://root", false),
                config("/api", "http://api", false),
                config("/api/admin", "http://admin", false)));
        RouteTable table = new RouteTable(proxyConfig);
        assertEquals("admin", table.resolve("/api/admin/x").orElseThrow().host());
        assertEquals("api", table.resolve("/api/x").orElseThrow().host());
        assertEquals("root", table.resolve("/x").orElseThrow().host());
    }

    @Test
    void rejectsDuplicatePrefixes() {
        ProxyConfig proxyConfig = new FakeConfig(List.of(config("/api", "http://a", false), config("/api/", "http://b", false)));
        assertThrows(IllegalStateException.class, () -> new RouteTable(proxyConfig));
    }

    private record FakeConfig(List<ProxyConfig.Route> routes) implements ProxyConfig {
        public java.time.Duration connectTimeout() { return java.time.Duration.ofSeconds(1); }
        public java.time.Duration readTimeout() { return java.time.Duration.ofSeconds(1); }
        public boolean preserveHost() { return false; }
        public boolean trustForwardedHeaders() { return false; }
        public Pool pool() { return null; }
    }
}
