package dev.fruche.reverseproxy;

import io.vertx.core.MultiMap;

import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

/** Header rules shared by the request and response directions. */
final class ProxyHeaders {

    static final String X_FORWARDED_FOR = "X-Forwarded-For";
    static final String X_FORWARDED_PROTO = "X-Forwarded-Proto";
    static final String X_FORWARDED_HOST = "X-Forwarded-Host";
    static final String X_FORWARDED_PORT = "X-Forwarded-Port";
    static final String X_REQUEST_ID = "X-Request-Id";

    /** Hop-by-hop headers (RFC 9110 section 7.6.1), plus the non-standard Proxy-Connection. */
    private static final Set<String> HOP_BY_HOP = Set.of(
            "connection", "keep-alive", "proxy-connection", "proxy-authenticate", "proxy-authorization",
            "te", "trailer", "transfer-encoding", "upgrade");

    private ProxyHeaders() {
    }

    /**
     * Copies end-to-end headers from {@code source} to a new map: hop-by-hop headers, headers named in
     * {@code Connection}, and {@code Host} are left out.
     */
    static MultiMap copyEndToEnd(MultiMap source) {
        Set<String> excluded = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        excluded.addAll(HOP_BY_HOP);
        excluded.add("host");
        for (String connection : source.getAll("Connection")) {
            for (String token : connection.split(",")) {
                String name = token.trim();
                if (!name.isEmpty()) {
                    excluded.add(name.toLowerCase(Locale.ROOT));
                }
            }
        }
        MultiMap target = MultiMap.caseInsensitiveMultiMap();
        source.forEach(entry -> {
            if (!excluded.contains(entry.getKey())) {
                target.add(entry.getKey(), entry.getValue());
            }
        });
        return target;
    }
}
