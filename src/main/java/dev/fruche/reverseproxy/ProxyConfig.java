package dev.fruche.reverseproxy;

import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithDefault;

import java.time.Duration;
import java.util.List;

/**
 * Type-safe configuration of the reverse proxy, bound from the {@code proxy.*} properties.
 */
@ConfigMapping(prefix = "proxy")
public interface ProxyConfig {

    /** The routes, matched by longest path prefix first. At least one is required. */
    List<Route> routes();

    /** Maximum time to establish a TCP (and TLS) connection to the upstream. */
    @WithDefault("5s")
    Duration connectTimeout();

    /** Maximum time without receiving data from the upstream before the request fails with 504. */
    @WithDefault("30s")
    Duration readTimeout();

    /**
     * When {@code true}, the client's original {@code Host} header is sent upstream;
     * when {@code false}, it is replaced by the upstream's host and port.
     */
    @WithDefault("false")
    boolean preserveHost();

    /**
     * When {@code true}, incoming {@code X-Forwarded-*} headers are kept and appended to.
     * Only enable this when the proxy itself sits behind a trusted proxy or load balancer;
     * otherwise clients could spoof their address.
     */
    @WithDefault("false")
    boolean trustForwardedHeaders();

    /** Connection pool to the upstreams. */
    Pool pool();

    interface Route {

        /** Path prefix, e.g. {@code /api}. {@code /} matches every request. */
        String prefix();

        /** Upstream base URL, e.g. {@code http://backend:8080} or {@code https://backend/base}. */
        String target();

        /** When {@code true}, the prefix is removed before forwarding ({@code /api/users -> /users}). */
        @WithDefault("false")
        boolean stripPrefix();
    }

    interface Pool {

        /** Maximum HTTP/1.1 connections per upstream host. */
        @WithDefault("100")
        int maxSize();

        /** Maximum requests waiting for a pooled connection; -1 means unbounded. */
        @WithDefault("1000")
        int maxWaitQueueSize();
    }
}
