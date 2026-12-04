package dev.fruche.reverseproxy;

import com.github.tomakehurst.wiremock.WireMockServer;
import io.quarkus.test.common.QuarkusTestResourceLifecycleManager;

import java.io.IOException;
import java.net.ServerSocket;
import java.util.Map;

import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;

/** Starts a WireMock server as the upstream and points the proxy routes at it. */
public class WireMockBackend implements QuarkusTestResourceLifecycleManager {

    private WireMockServer server;

    @Override
    public Map<String, String> start() {
        server = new WireMockServer(options().dynamicPort());
        server.start();
        String backend = "http://localhost:" + server.port();
        return Map.ofEntries(
                Map.entry("test.wiremock.port", String.valueOf(server.port())),
                Map.entry("proxy.routes[0].prefix", "/api"),
                Map.entry("proxy.routes[0].target", backend),
                Map.entry("proxy.routes[0].strip-prefix", "true"),
                Map.entry("proxy.routes[1].prefix", "/plain"),
                Map.entry("proxy.routes[1].target", backend),
                Map.entry("proxy.routes[1].strip-prefix", "false"),
                Map.entry("proxy.routes[2].prefix", "/based"),
                Map.entry("proxy.routes[2].target", backend + "/base/"),
                Map.entry("proxy.routes[2].strip-prefix", "true"),
                Map.entry("proxy.routes[3].prefix", "/down"),
                Map.entry("proxy.routes[3].target", "http://localhost:" + closedPort()),
                Map.entry("proxy.read-timeout", "1s"),
                Map.entry("proxy.connect-timeout", "1s"));
    }

    @Override
    public void stop() {
        if (server != null) {
            server.stop();
        }
    }

    /** A port nothing listens on, so connections are refused. */
    private static int closedPort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
