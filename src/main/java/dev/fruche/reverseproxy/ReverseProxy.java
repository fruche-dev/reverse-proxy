package dev.fruche.reverseproxy;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.netty.channel.ConnectTimeoutException;
import io.vertx.core.Future;
import io.vertx.core.MultiMap;
import io.vertx.core.Vertx;
import io.vertx.core.http.HttpClient;
import io.vertx.core.http.HttpClientOptions;
import io.vertx.core.http.HttpClientRequest;
import io.vertx.core.http.HttpClientResponse;
import io.vertx.core.http.HttpHeaders;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.core.http.HttpServerResponse;
import io.vertx.core.http.HttpVersion;
import io.vertx.core.http.PoolOptions;
import io.vertx.core.http.RequestOptions;
import io.vertx.core.net.HostAndPort;
import io.vertx.core.net.SocketAddress;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import org.jboss.logging.Logger;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Catch-all Vert.x route that forwards every request to the upstream chosen by {@link RouteTable}.
 * Request and response bodies are streamed with back-pressure, never buffered whole.
 */
@ApplicationScoped
public class ReverseProxy {

    private static final Logger LOG = Logger.getLogger(ReverseProxy.class);

    private final ProxyConfig config;
    private final RouteTable routes;
    private final MeterRegistry registry;
    private final HttpClient client;

    public ReverseProxy(Vertx vertx, ProxyConfig config, RouteTable routes, MeterRegistry registry) {
        this.config = config;
        this.routes = routes;
        this.registry = registry;
        HttpClientOptions options = new HttpClientOptions()
                .setConnectTimeout(Math.toIntExact(config.connectTimeout().toMillis()))
                .setKeepAlive(true)
                .setVerifyHost(true)
                .setDecompressionSupported(false);
        PoolOptions pool = new PoolOptions()
                .setHttp1MaxSize(config.pool().maxSize())
                .setMaxWaitQueueSize(config.pool().maxWaitQueueSize());
        this.client = vertx.createHttpClient(options, pool);
    }

    void registerRoute(@Observes Router router) {
        for (Route route : routes.routes()) {
            LOG.infof("Proxy route %s -> %s%s", route.prefix(), route.target(), route.stripPrefix() ? " (prefix stripped)" : "");
        }
        router.route().handler(this::handle);
    }

    @PreDestroy
    void close() {
        client.close();
    }

    private void handle(RoutingContext ctx) {
        HttpServerRequest request = ctx.request();
        String requestId = requestId(request);
        String path = ctx.normalizedPath();

        Route route = routes.resolve(path).orElse(null);
        if (route == null) {
            sendError(ctx, 404, "Not Found", requestId);
            return;
        }

        // Hold the body until the upstream request is ready to receive it.
        request.pause();
        long start = System.nanoTime();

        String query = request.query();
        String upstreamUri = route.upstreamPath(path) + (query == null ? "" : "?" + query);
        RequestOptions options = new RequestOptions()
                .setMethod(request.method())
                .setServer(SocketAddress.inetSocketAddress(route.port(), route.host()))
                .setSsl(route.ssl())
                .setURI(upstreamUri)
                .setFollowRedirects(false)
                .setIdleTimeout(config.readTimeout().toMillis())
                .setHeaders(requestHeaders(request, requestId));
        if (config.preserveHost() && request.authority() != null) {
            HostAndPort authority = request.authority();
            options.setHost(authority.host())
                    .setPort(authority.port() != -1 ? authority.port() : Route.defaultPort(request.scheme()));
        } else {
            options.setHost(route.host()).setPort(route.port());
        }

        client.request(options)
                .compose(upstreamRequest -> {
                    // If the client goes away, stop the upstream exchange too.
                    ctx.response().closeHandler(v -> upstreamRequest.reset());
                    return hasBody(request) ? upstreamRequest.send(request) : upstreamRequest.send();
                })
                .onSuccess(upstreamResponse -> forwardResponse(ctx, route, upstreamResponse, requestId, start))
                .onFailure(failure -> handleFailure(ctx, route, failure, requestId, start));
    }

    private MultiMap requestHeaders(HttpServerRequest request, String requestId) {
        MultiMap headers = ProxyHeaders.copyEndToEnd(request.headers());
        headers.set(ProxyHeaders.X_REQUEST_ID, requestId);

        String clientIp = request.remoteAddress() == null ? null : request.remoteAddress().hostAddress();
        String priorFor = config.trustForwardedHeaders() ? String.join(", ", request.headers().getAll(ProxyHeaders.X_FORWARDED_FOR)) : "";
        if (clientIp != null) {
            headers.set(ProxyHeaders.X_FORWARDED_FOR, priorFor.isBlank() ? clientIp : priorFor + ", " + clientIp);
        } else if (priorFor.isBlank()) {
            headers.remove(ProxyHeaders.X_FORWARDED_FOR);
        }

        HostAndPort authority = request.authority();
        setForwarded(headers, request, ProxyHeaders.X_FORWARDED_PROTO, request.scheme());
        setForwarded(headers, request, ProxyHeaders.X_FORWARDED_HOST, authority == null ? null : authority.toString());
        String port = authority == null ? null
                : String.valueOf(authority.port() != -1 ? authority.port() : Route.defaultPort(request.scheme()));
        setForwarded(headers, request, ProxyHeaders.X_FORWARDED_PORT, port);
        return headers;
    }

    private void setForwarded(MultiMap headers, HttpServerRequest request, String name, String value) {
        if (config.trustForwardedHeaders() && request.headers().contains(name)) {
            return; // keep what the trusted proxy in front of us said
        }
        if (value == null) {
            headers.remove(name);
        } else {
            headers.set(name, value);
        }
    }

    private static boolean hasBody(HttpServerRequest request) {
        MultiMap headers = request.headers();
        String contentLength = headers.get(HttpHeaders.CONTENT_LENGTH);
        if (contentLength != null) {
            return !"0".equals(contentLength.trim());
        }
        if (headers.contains(HttpHeaders.TRANSFER_ENCODING)) {
            return true;
        }
        // HTTP/2 has no Transfer-Encoding: a body is present unless the stream already ended.
        return request.version() == HttpVersion.HTTP_2 && !request.isEnded();
    }

    private void forwardResponse(RoutingContext ctx, Route route, HttpClientResponse upstream, String requestId, long start) {
        HttpServerResponse response = ctx.response();
        if (response.closed()) {
            upstream.request().reset();
            return;
        }
        response.setStatusCode(upstream.statusCode());
        if (upstream.statusMessage() != null) {
            response.setStatusMessage(upstream.statusMessage());
        }
        MultiMap headers = ProxyHeaders.copyEndToEnd(upstream.headers());
        String location = headers.get(HttpHeaders.LOCATION);
        if (location != null) {
            headers.set(HttpHeaders.LOCATION, rewriteLocation(location, route, ctx.request()));
        }
        headers.set(ProxyHeaders.X_REQUEST_ID, requestId);
        response.headers().addAll(headers);

        response.send(upstream).onComplete(ar -> {
            record(route, String.valueOf(upstream.statusCode()), start);
            if (ar.failed()) {
                LOG.warnf("Streaming response from %s failed [requestId=%s]: %s", route.target(), requestId, ar.cause().toString());
                if (!response.closed()) {
                    response.reset();
                }
            }
        });
    }

    /**
     * Rewrites a redirect that points at the upstream so it points at the proxy instead.
     * Locations to other hosts are left unchanged.
     */
    static String rewriteLocation(String location, Route route, HttpServerRequest request) {
        URI uri;
        try {
            uri = new URI(location);
        } catch (URISyntaxException e) {
            return location;
        }
        boolean absolute = uri.isAbsolute();
        if (absolute && !route.isUpstream(uri)) {
            return location;
        }
        if (!absolute && (uri.getRawPath() == null || !uri.getRawPath().startsWith("/"))) {
            return location; // relative to the current path: still correct behind the proxy
        }
        String clientPath = route.clientPath(uri.getRawPath() == null || uri.getRawPath().isEmpty() ? "/" : uri.getRawPath());
        if (clientPath == null) {
            return location;
        }
        StringBuilder rewritten = new StringBuilder();
        if (absolute) {
            HostAndPort authority = request.authority();
            if (authority == null) {
                return location;
            }
            rewritten.append(request.scheme()).append("://").append(authority);
        }
        rewritten.append(clientPath);
        if (uri.getRawQuery() != null) {
            rewritten.append('?').append(uri.getRawQuery());
        }
        if (uri.getRawFragment() != null) {
            rewritten.append('#').append(uri.getRawFragment());
        }
        return rewritten.toString();
    }

    private void handleFailure(RoutingContext ctx, Route route, Throwable failure, String requestId, long start) {
        int status = isTimeout(failure) ? 504 : 502;
        record(route, String.valueOf(status), start);
        LOG.warnf("Upstream %s failed [requestId=%s]: %s", route.target(), requestId, failure.toString());
        HttpServerResponse response = ctx.response();
        if (response.closed()) {
            return;
        }
        if (response.headWritten()) {
            response.reset();
            return;
        }
        ctx.request().resume();
        sendError(ctx, status, status == 504 ? "Gateway Timeout" : "Bad Gateway", requestId);
    }

    static boolean isTimeout(Throwable failure) {
        for (Throwable t = failure; t != null; t = t.getCause()) {
            if (t instanceof TimeoutException || t instanceof ConnectTimeoutException) {
                return true;
            }
        }
        return false;
    }

    private static void sendError(RoutingContext ctx, int status, String message, String requestId) {
        ctx.response()
                .setStatusCode(status)
                .putHeader(HttpHeaders.CONTENT_TYPE, "text/plain; charset=utf-8")
                .putHeader(ProxyHeaders.X_REQUEST_ID, requestId)
                .end(message);
    }

    /** Reuses the client's request id, or creates one; it is also set on the request for the access log. */
    private static String requestId(HttpServerRequest request) {
        String id = request.getHeader(ProxyHeaders.X_REQUEST_ID);
        if (id == null || id.isBlank() || id.length() > 128) {
            id = UUID.randomUUID().toString();
            request.headers().set(ProxyHeaders.X_REQUEST_ID, id);
        }
        return id;
    }

    private void record(Route route, String status, long start) {
        Timer.builder("proxy.upstream.requests")
                .description("Requests forwarded to an upstream, by route and response status")
                .tag("route", route.prefix())
                .tag("status", status)
                .register(registry)
                .record(System.nanoTime() - start, TimeUnit.NANOSECONDS);
    }
}
