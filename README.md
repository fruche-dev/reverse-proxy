# reverse-proxy

A basic HTTP reverse proxy built with **Quarkus 3.40.1** on **Java 25**. It accepts any request and forwards it to a configured upstream (backend) server, then streams the response back to the client.

## Features

- **Catch-all forwarding:** every method, path and query string is forwarded. Request and response bodies are streamed with back-pressure, never buffered whole.
- **Prefix routing:** several routes, longest prefix first, with optional prefix stripping and an optional base path on the target (`/api/users` → `http://backend/base/users`).
- **Header handling:**
  - Hop-by-hop headers (RFC 9110 §7.6.1, plus those named in `Connection`) are removed in both directions.
  - `X-Forwarded-For`, `-Proto`, `-Host` and `-Port` are added.
  - The `Host` header is rewritten to the upstream, or kept (`proxy.preserve-host`).
- **Redirects:** a `Location` that points at the upstream is rewritten to point at the proxy.
- **Errors:**
  - `404` when no route matches.
  - `502` when the upstream is unreachable.
  - `504` on connect or read timeout.

  Error bodies never contain internal details.
- **No open proxy:** requests only ever go to configured targets.
- **Connection pooling** with keep-alive to upstreams. Pool size and wait queue are configurable.
- **Request IDs:** `X-Request-Id` is reused or generated, sent upstream, returned to the client and written to the access log.
- **Observability:** access log, health checks and Prometheus metrics. Health and metrics are on a separate management port, so every path on the main port is proxied.
- **Graceful shutdown:** in-flight requests get up to 10s to finish.

## Running

Requires JDK 25. The Maven wrapper downloads Maven itself.

Development mode, with live reload:

```bash
./mvnw quarkus:dev
```

Build and run the packaged app, pointing it at your backend:

```bash
./mvnw package
```

```bash
PROXY_ROUTES_0__TARGET=http://client-server:8080 java -jar target/quarkus-app/quarkus-run.jar
```

| Port | Serves |
|------|--------|
| 8080 | Proxy (all paths are forwarded) |
| 9000 | `/q/health`, `/q/health/live`, `/q/health/ready`, `/q/metrics` |

### With Docker Compose

`compose.yaml` builds the image from the `Dockerfile` and runs the proxy in front of a demo backend ([traefik/whoami](https://github.com/traefik/whoami)). The demo backend echoes every request it receives, so you can see the headers the proxy adds. You only need Docker; no local JDK is required.

```bash
docker compose up --build
```

```bash
curl http://localhost:8080/hello
```

To proxy to your own server instead, set `PROXY_TARGET`, either in your shell or in a `.env` file next to `compose.yaml`. To reach a server running on the Docker host, use `host.docker.internal`:

```bash
PROXY_TARGET=http://host.docker.internal:3000 docker compose up --build reverse-proxy
```

| Variable | Default | Description |
|----------|---------|-------------|
| `PROXY_TARGET` | `http://backend:80` | Upstream for the `/` route. |
| `PROXY_PORT` | `8080` | Host port for proxy traffic. |
| `MANAGEMENT_PORT` | `9000` | Host port for health and metrics, published on `127.0.0.1` only. |
| `PROXY_CONNECT_TIMEOUT`, `PROXY_READ_TIMEOUT` | `5s`, `30s` | See the configuration table below. |
| `PROXY_PRESERVE_HOST`, `PROXY_TRUST_FORWARDED_HEADERS` | `false` | See the configuration table below. |

The image runs as a non-root user on a JRE-only base. Compose checks the container's health through `/q/health/ready`. Extra JVM flags can be passed with `JAVA_TOOL_OPTIONS`.

For more routes, add `PROXY_ROUTES_1__PREFIX`, `PROXY_ROUTES_1__TARGET` and so on under `environment` in `compose.yaml`.

## Configuration

Set these in `src/main/resources/application.properties` or as environment variables (`proxy.routes[0].target` → `PROXY_ROUTES_0__TARGET`).

| Property | Default | Description |
|----------|---------|-------------|
| `proxy.routes[n].prefix` | – | Path prefix; `/` matches everything. Longest prefix wins. |
| `proxy.routes[n].target` | – | Upstream base URL, `http(s)://host[:port][/base-path]`. |
| `proxy.routes[n].strip-prefix` | `false` | Remove the prefix before forwarding. |
| `proxy.connect-timeout` | `5s` | Time allowed to connect to the upstream. Exceeding it gives `504`. |
| `proxy.read-timeout` | `30s` | Time allowed without data from the upstream. Exceeding it gives `504`. |
| `proxy.preserve-host` | `false` | Send the client's `Host` header upstream instead of the upstream's. |
| `proxy.trust-forwarded-headers` | `false` | Keep and append to incoming `X-Forwarded-*` headers. Only enable this behind a trusted load balancer. |
| `proxy.pool.max-size` | `100` | Max HTTP/1.1 connections per upstream. |
| `proxy.pool.max-wait-queue-size` | `1000` | Max requests waiting for a connection. |

Example with two backends:

```properties
proxy.routes[0].prefix=/api
proxy.routes[0].target=http://api-server:8080
proxy.routes[0].strip-prefix=true
proxy.routes[1].prefix=/
proxy.routes[1].target=http://web-server:3000
```

The configuration is validated at startup. Invalid URLs, non-http(s) schemes, missing routes or duplicate prefixes stop the application with a clear error.

Upstream HTTPS uses the JVM's default truststore, with hostname verification on.

## Metrics

`proxy_upstream_requests_seconds` is a timer tagged with `route` (the prefix) and `status` (the upstream status, or `502`/`504` for proxy errors). The Vert.x per-URI HTTP metrics are turned off because a catch-all proxy would create one series per distinct path.

## Tests

```bash
./mvnw verify
```

- `RouteTest` covers prefix matching, path mapping and config validation.
- `ReverseProxyTest` runs the proxy against a WireMock upstream. It covers forwarding, header rules, redirects, HEAD requests, 8 MB streaming in both directions, and the 404/502/504 responses, plus health and metrics.

## Not yet included

Possible next steps: load balancing across several upstream instances (SmallRye Stork), retries and circuit breaking, WebSocket pass-through, rate limiting, authentication at the edge, CORS, and TLS termination settings.
