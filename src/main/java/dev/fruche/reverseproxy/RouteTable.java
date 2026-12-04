package dev.fruche.reverseproxy;

import jakarta.enterprise.context.ApplicationScoped;

import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Resolves a request path to a route. Routes are validated once at startup and
 * matched by longest prefix, so {@code /api/admin} wins over {@code /api}, which wins over {@code /}.
 */
@ApplicationScoped
public class RouteTable {

    private final List<Route> routes;

    public RouteTable(ProxyConfig config) {
        if (config.routes().isEmpty()) {
            throw new IllegalStateException("No proxy routes configured: set proxy.routes[0].prefix and proxy.routes[0].target");
        }
        List<Route> built = config.routes().stream().map(Route::of).toList();
        Set<String> prefixes = new HashSet<>();
        for (Route route : built) {
            if (!prefixes.add(route.prefix())) {
                throw new IllegalStateException("Duplicate proxy route prefix '" + route.prefix() + "'");
            }
        }
        this.routes = built.stream()
                .sorted(Comparator.comparingInt((Route r) -> r.prefix().length()).reversed())
                .toList();
    }

    public Optional<Route> resolve(String path) {
        return routes.stream().filter(route -> route.matches(path)).findFirst();
    }

    public List<Route> routes() {
        return routes;
    }
}
