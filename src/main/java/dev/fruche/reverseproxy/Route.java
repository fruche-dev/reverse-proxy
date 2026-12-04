package dev.fruche.reverseproxy;

import java.net.URI;
import java.net.URISyntaxException;

/**
 * A validated route: requests whose path matches {@link #prefix()} are forwarded to the upstream.
 *
 * @param prefix      normalized path prefix, without trailing slash (except the root prefix {@code /})
 * @param scheme      {@code http} or {@code https}
 * @param host        upstream host
 * @param port        upstream port (explicit or the scheme's default)
 * @param basePath    upstream base path, without trailing slash; empty for none
 * @param stripPrefix whether the prefix is removed before forwarding
 */
public record Route(String prefix, String scheme, String host, int port, String basePath, boolean stripPrefix) {

    /** Builds a route from configuration, failing fast on anything that is not a plain http(s) base URL. */
    public static Route of(ProxyConfig.Route config) {
        String prefix = normalizePrefix(config.prefix());
        URI target;
        try {
            target = new URI(config.target().trim());
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("Invalid proxy target '" + config.target() + "': " + e.getMessage(), e);
        }
        String scheme = target.getScheme() == null ? null : target.getScheme().toLowerCase();
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            throw new IllegalArgumentException("Proxy target '" + config.target() + "' must use http or https");
        }
        if (target.getHost() == null) {
            throw new IllegalArgumentException("Proxy target '" + config.target() + "' has no host");
        }
        if (target.getRawQuery() != null || target.getRawFragment() != null || target.getRawUserInfo() != null) {
            throw new IllegalArgumentException(
                    "Proxy target '" + config.target() + "' must not contain user info, a query or a fragment");
        }
        int port = target.getPort() != -1 ? target.getPort() : defaultPort(scheme);
        String basePath = target.getRawPath() == null ? "" : stripTrailingSlash(target.getRawPath());
        return new Route(prefix, scheme, target.getHost(), port, basePath, config.stripPrefix());
    }

    public boolean ssl() {
        return "https".equals(scheme);
    }

    /** Whether this route handles the given (normalized) request path. */
    public boolean matches(String path) {
        return "/".equals(prefix) || path.equals(prefix) || path.startsWith(prefix + "/");
    }

    /** Maps a matched request path to the path sent upstream. */
    public String upstreamPath(String path) {
        String rest = stripPrefix && !"/".equals(prefix) ? path.substring(prefix.length()) : path;
        String result = basePath + rest;
        return result.isEmpty() ? "/" : result;
    }

    /**
     * Maps an upstream path back to the path the client would use, i.e. the inverse of
     * {@link #upstreamPath(String)}. Returns {@code null} when the path is outside this route.
     */
    public String clientPath(String upstreamPath) {
        String rest;
        if (basePath.isEmpty()) {
            rest = upstreamPath;
        } else if (upstreamPath.equals(basePath) || upstreamPath.startsWith(basePath + "/")) {
            rest = upstreamPath.substring(basePath.length());
        } else {
            return null;
        }
        if (stripPrefix && !"/".equals(prefix)) {
            return prefix + rest;
        }
        return rest.isEmpty() ? "/" : rest;
    }

    /** Whether the URI points to this route's upstream (same scheme, host and port). */
    public boolean isUpstream(URI uri) {
        if (uri.getScheme() == null || uri.getHost() == null) {
            return false;
        }
        String uriScheme = uri.getScheme().toLowerCase();
        int uriPort = uri.getPort() != -1 ? uri.getPort() : defaultPort(uriScheme);
        return uriScheme.equals(scheme) && uri.getHost().equalsIgnoreCase(host) && uriPort == port;
    }

    /** The upstream base URL, for logs. */
    public String target() {
        return scheme + "://" + host + ":" + port + basePath;
    }

    static int defaultPort(String scheme) {
        return "https".equals(scheme) ? 443 : 80;
    }

    private static String normalizePrefix(String prefix) {
        String p = prefix == null ? "" : prefix.trim();
        if (!p.startsWith("/")) {
            throw new IllegalArgumentException("Proxy route prefix '" + prefix + "' must start with '/'");
        }
        String normalized = stripTrailingSlash(p);
        return normalized.isEmpty() ? "/" : normalized;
    }

    private static String stripTrailingSlash(String s) {
        String result = s;
        while (result.endsWith("/")) {
            result = result.substring(0, result.length() - 1);
        }
        return result;
    }
}
