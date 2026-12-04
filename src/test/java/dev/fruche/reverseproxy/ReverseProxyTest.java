package dev.fruche.reverseproxy;

import com.github.tomakehurst.wiremock.client.WireMock;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.RestAssured;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.absent;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.head;
import static com.github.tomakehurst.wiremock.client.WireMock.matching;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.emptyString;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.matchesPattern;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;

@QuarkusTest
@QuarkusTestResource(WireMockBackend.class)
class ReverseProxyTest {

    @ConfigProperty(name = "test.wiremock.port")
    int backendPort;

    private WireMock backend;

    @BeforeEach
    void resetBackend() {
        backend = new WireMock("localhost", backendPort);
        backend.resetMappings();
        backend.resetRequests();
    }

    @Test
    void forwardsMethodPathQueryAndBody() {
        backend.register(post(urlEqualTo("/users?x=1&y=a%20b"))
                .withRequestBody(WireMock.equalTo("{\"name\":\"ada\"}"))
                .willReturn(aResponse().withStatus(201).withHeader("X-Backend", "yes").withBody("created")));

        given().urlEncodingEnabled(false).contentType("application/json").body("{\"name\":\"ada\"}")
                .when().post("/api/users?x=1&y=a%20b")
                .then().statusCode(201)
                .header("X-Backend", "yes")
                .body(is("created"));
    }

    @Test
    void keepsPrefixWhenNotStripped() {
        backend.register(get(urlEqualTo("/plain/items")).willReturn(aResponse().withBody("items")));

        given().when().get("/plain/items").then().statusCode(200).body(is("items"));
    }

    @Test
    void prependsTargetBasePath() {
        backend.register(get(urlEqualTo("/base/x")).willReturn(aResponse().withBody("based")));
        backend.register(get(urlEqualTo("/base")).willReturn(aResponse().withBody("root")));

        given().when().get("/based/x").then().statusCode(200).body(is("based"));
        given().when().get("/based").then().statusCode(200).body(is("root"));
    }

    @Test
    void doesNotMatchPartialPrefix() {
        // "/apiary" must not be routed by the "/api" route
        given().when().get("/apiary").then().statusCode(404);
    }

    @Test
    void returnsUpstreamStatusCodes() {
        backend.register(get(urlEqualTo("/missing")).willReturn(aResponse().withStatus(404).withBody("nope")));
        backend.register(get(urlEqualTo("/broken")).willReturn(aResponse().withStatus(500)));

        given().when().get("/api/missing").then().statusCode(404).body(is("nope"));
        given().when().get("/api/broken").then().statusCode(500);
    }

    @Test
    void rewritesRequestHeaders() {
        backend.register(get(urlEqualTo("/headers")).willReturn(aResponse().withStatus(204)));

        given().header("X-Custom", "kept")
                .header("Connection", "keep-alive, X-Secret")
                .header("X-Secret", "hop-by-hop because Connection names it")
                .header("Proxy-Authorization", "Basic c2VjcmV0")
                .header("X-Forwarded-For", "6.6.6.6")
                .when().get("/api/headers")
                .then().statusCode(204);

        backend.verifyThat(getRequestedFor(urlEqualTo("/headers"))
                .withHeader("X-Custom", equalTo("kept"))
                .withHeader("X-Secret", absent())
                .withHeader("Proxy-Authorization", absent())
                .withHeader("Host", equalTo("localhost:" + backendPort))
                // untrusted client value is replaced, not appended to
                .withHeader("X-Forwarded-For", equalTo("127.0.0.1"))
                .withHeader("X-Forwarded-Proto", equalTo("http"))
                .withHeader("X-Forwarded-Host", equalTo("localhost:" + RestAssured.port))
                .withHeader("X-Forwarded-Port", equalTo(String.valueOf(RestAssured.port)))
                .withHeader("X-Request-Id", matching("[0-9a-f-]{36}")));
    }

    @Test
    void stripsHopByHopResponseHeaders() {
        backend.register(get(urlEqualTo("/hop")).willReturn(aResponse()
                .withHeader("Keep-Alive", "timeout=5")
                .withHeader("Proxy-Authenticate", "Basic")
                .withHeader("X-End-To-End", "kept")
                .withBody("ok")));

        given().when().get("/api/hop").then().statusCode(200)
                .header("Keep-Alive", nullValue())
                .header("Proxy-Authenticate", nullValue())
                .header("X-End-To-End", "kept");
    }

    @Test
    void generatesOrReusesRequestId() {
        backend.register(get(urlEqualTo("/id")).willReturn(aResponse().withBody("ok")));

        given().when().get("/api/id").then().statusCode(200).header("X-Request-Id", matchesPattern("[0-9a-f-]{36}"));
        given().header("X-Request-Id", "abc-123").when().get("/api/id").then().statusCode(200).header("X-Request-Id", "abc-123");
        backend.verifyThat(getRequestedFor(urlEqualTo("/id")).withHeader("X-Request-Id", equalTo("abc-123")));
    }

    @Test
    void rewritesRedirectsToTheUpstream() {
        String proxy = "http://localhost:" + RestAssured.port;
        backend.register(get(urlEqualTo("/absolute")).willReturn(aResponse().withStatus(302)
                .withHeader("Location", "http://localhost:" + backendPort + "/users/1?tab=a")));
        backend.register(get(urlEqualTo("/relative")).willReturn(aResponse().withStatus(301).withHeader("Location", "/new")));
        backend.register(get(urlEqualTo("/external")).willReturn(aResponse().withStatus(302)
                .withHeader("Location", "https://example.com/login")));
        backend.register(get(urlEqualTo("/base/old")).willReturn(aResponse().withStatus(302).withHeader("Location", "/base/new")));

        given().redirects().follow(false).when().get("/api/absolute")
                .then().statusCode(302).header("Location", proxy + "/api/users/1?tab=a");
        given().redirects().follow(false).when().get("/api/relative")
                .then().statusCode(301).header("Location", "/api/new");
        given().redirects().follow(false).when().get("/api/external")
                .then().statusCode(302).header("Location", "https://example.com/login");
        given().redirects().follow(false).when().get("/based/old")
                .then().statusCode(302).header("Location", "/based/new");
    }

    @Test
    void handlesHeadRequests() {
        backend.register(head(urlEqualTo("/doc")).willReturn(aResponse().withHeader("Content-Length", "1234")));

        given().when().head("/api/doc").then().statusCode(200).body(emptyString());
    }

    @Test
    void streamsLargeBodiesBothWays() {
        byte[] payload = new byte[8 * 1024 * 1024];
        Arrays.fill(payload, (byte) 'x');
        backend.register(post(urlEqualTo("/upload")).willReturn(aResponse().withStatus(200).withBody("stored")));
        backend.register(get(urlEqualTo("/download")).willReturn(aResponse().withBody(payload)));

        given().body(payload).when().post("/api/upload").then().statusCode(200).body(is("stored"));
        backend.verifyThat(postRequestedFor(urlEqualTo("/upload")).withHeader("Content-Length", equalTo(String.valueOf(payload.length))));

        byte[] downloaded = given().when().get("/api/download").then().statusCode(200).extract().asByteArray();
        assertArrayEquals(payload, downloaded);
    }

    @Test
    void returns404WhenNoRouteMatches() {
        given().when().get("/nowhere").then().statusCode(404)
                .header("X-Request-Id", notNullValue())
                .body(is("Not Found"));
    }

    @Test
    void returns502WhenUpstreamIsUnreachable() {
        given().when().get("/down/anything").then().statusCode(502)
                .header("X-Request-Id", notNullValue())
                .body(is("Bad Gateway"));
    }

    @Test
    void returns504WhenUpstreamIsTooSlow() {
        backend.register(get(urlEqualTo("/slow")).willReturn(aResponse().withFixedDelay(3000).withBody("late")));

        given().when().get("/api/slow").then().statusCode(504).body(is("Gateway Timeout"));
    }

    @Test
    void exposesHealthAndMetricsOnManagementPort() {
        backend.register(get(urlEqualTo("/metered")).willReturn(aResponse().withBody("ok")));
        given().when().get("/api/metered").then().statusCode(200);

        int managementPort = 9001; // Quarkus default management port in tests
        given().port(managementPort).when().get("/q/health").then().statusCode(200).body(containsString("UP"));
        given().port(managementPort).when().get("/q/metrics").then().statusCode(200)
                .body(containsString("proxy_upstream_requests_seconds_count{route=\"/api\",status=\"200\"}"));
    }
}
