package cn.kong.eon.identity;

import cn.kong.eon.config.EonProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class ScanIdentityVerifierTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private HttpServer server;
    private String baseUrl;
    private volatile String responseBody =
            "{\"code\":200,\"msg\":\"success\",\"data\":{\"valid\":true,\"sub\":\"sub-001\"}}";
    private volatile int responseStatus = 200;
    private final AtomicInteger calls = new AtomicInteger();

    @BeforeEach
    void startStub() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            calls.incrementAndGet();
            byte[] bytes = responseBody.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(responseStatus, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stopStub() {
        server.stop(0);
    }

    private ScanIdentityVerifier verifier() {
        EonProperties.Identity identity = new EonProperties.Identity(baseUrl, 5, 2, 100);
        EonProperties properties = new EonProperties(
                null, null, null, null, null, null, null, null, null, null, null, identity, null, null);
        return new ScanIdentityVerifier(mapper, properties);
    }

    private static String token(String sub, long exp) {
        String payload = "{\"sub\":\"" + sub + "\",\"iat\":" + Instant.now().getEpochSecond()
                + ",\"exp\":" + exp + "}";
        String encoded = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(payload.getBytes(StandardCharsets.UTF_8));
        return "v1." + encoded + ".sig";
    }

    @Test
    void validTokenReturnsSubAndCaches() {
        ScanIdentityVerifier verifier = verifier();
        String token = token("sub-001", Instant.now().getEpochSecond() + 3600);
        assertThat(verifier.verify(token)).isEqualTo("sub-001");
        assertThat(verifier.verify(token)).isEqualTo("sub-001");
        assertThat(calls.get()).isEqualTo(1);
    }

    @Test
    void invalidTokenReturnsNull() {
        responseBody = "{\"code\":200,\"msg\":\"success\",\"data\":{\"valid\":false,\"sub\":null}}";
        assertThat(verifier().verify(token("x", Instant.now().getEpochSecond() + 3600))).isNull();
    }

    @Test
    void httpErrorReturnsNull() {
        responseStatus = 500;
        assertThat(verifier().verify(token("x", Instant.now().getEpochSecond() + 3600))).isNull();
    }

    @Test
    void blankTokenReturnsNullWithoutRemoteCall() {
        assertThat(verifier().verify("")).isNull();
        assertThat(verifier().verify(null)).isNull();
        assertThat(calls.get()).isZero();
    }

    @Test
    void expiredCacheEntryReverifiesRemotely() throws Exception {
        ScanIdentityVerifier verifier = verifier();
        String token = token("sub-001", Instant.now().getEpochSecond() + 1);
        assertThat(verifier.verify(token)).isEqualTo("sub-001");
        assertThat(calls.get()).isEqualTo(1);
        Thread.sleep(1500);
        assertThat(verifier.verify(token)).isEqualTo("sub-001");
        assertThat(calls.get()).isEqualTo(2);
    }

    @Test
    void unreachableServerFailsClosed() {
        EonProperties.Identity identity = new EonProperties.Identity("http://127.0.0.1:1", 1, 1, 100);
        EonProperties properties = new EonProperties(
                null, null, null, null, null, null, null, null, null, null, null, identity, null, null);
        ScanIdentityVerifier verifier = new ScanIdentityVerifier(mapper, properties);
        assertThat(verifier.verify(token("x", Instant.now().getEpochSecond() + 3600))).isNull();
    }

    @Test
    void validTrueButBlankSubReturnsNull() {
        responseBody = "{\"code\":200,\"msg\":\"success\",\"data\":{\"valid\":true,\"sub\":\"\"}}";
        assertThat(verifier().verify(token("x", Instant.now().getEpochSecond() + 3600))).isNull();
    }

    @Test
    void nonJsonResponseFailsClosed() {
        responseBody = "not json";
        assertThat(verifier().verify(token("x", Instant.now().getEpochSecond() + 3600))).isNull();
    }

    @Test
    void tokenWithoutExpIsNotCached() {
        ScanIdentityVerifier verifier = verifier();
        assertThat(verifier.verify("opaque-token")).isEqualTo("sub-001");
        assertThat(verifier.verify("opaque-token")).isEqualTo("sub-001");
        assertThat(calls.get()).isEqualTo(2);
    }
}