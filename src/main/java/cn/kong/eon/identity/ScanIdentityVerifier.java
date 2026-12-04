package cn.kong.eon.identity;

import cn.kong.eon.config.EonProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Expiry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * 扫码身份验签：远程调用 eon-scan 验签 identity token，取 sub 作用户标识。
 * 验签结果按 token 自身有效期缓存，同一 token 的后续请求命中缓存直接放行，无需重复远程验签。
 * 远程不可达或验签失败一律返回 null（fail-closed），由上层拒绝请求。
 */
@Component
public class ScanIdentityVerifier implements IdentityVerifier {

    private static final Logger log = LoggerFactory.getLogger(ScanIdentityVerifier.class);
    private static final Base64.Decoder DECODER = Base64.getUrlDecoder();

    private final ObjectMapper mapper;
    private final HttpClient httpClient;
    private final String verifyUrl;
    private final Duration timeout;
    private final Cache<String, CachedIdentity> cache;

    public ScanIdentityVerifier(ObjectMapper mapper, EonProperties properties) {
        EonProperties.Identity config = properties.identity();
        this.mapper = mapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(config.connectTimeoutSeconds()))
                .build();
        this.verifyUrl = config.baseUrl() + "/api/auth/identity/verify";
        this.timeout = Duration.ofSeconds(config.timeoutSeconds());
        this.cache = Caffeine.newBuilder()
                .maximumSize(config.cacheMaxSize())
                .expireAfter(new Expiry<String, CachedIdentity>() {
                    @Override
                    public long expireAfterCreate(String key, CachedIdentity value, long currentTime) {
                        return ttlNanos(value.expiresAtEpochSeconds());
                    }

                    @Override
                    public long expireAfterUpdate(String key, CachedIdentity value, long currentTime,
                                                  long currentDuration) {
                        return ttlNanos(value.expiresAtEpochSeconds());
                    }

                    @Override
                    public long expireAfterRead(String key, CachedIdentity value, long currentTime,
                                                long currentDuration) {
                        return currentDuration;
                    }
                })
                .build();
    }

    @Override
    public String verify(String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        CachedIdentity cached = cache.getIfPresent(token);
        if (cached != null) {
            return cached.sub();
        }
        String sub = verifyRemote(token);
        if (sub == null) {
            return null;
        }
        long expiresAt = decodeExpiresAt(token);
        if (expiresAt > Instant.now().getEpochSecond()) {
            cache.put(token, new CachedIdentity(sub, expiresAt));
        }
        return sub;
    }

    // 远程验签：POST {token}，解析统一响应的 data.valid/sub；无效或异常返回 null
    private String verifyRemote(String token) {
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(verifyUrl))
                    .header("Content-Type", "application/json")
                    .timeout(timeout)
                    .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(Map.of("token", token))))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() / 100 != 2) {
                log.warn("身份验签 HTTP 异常 status={}", response.statusCode());
                return null;
            }
            JsonNode data = mapper.readTree(response.body()).path("data");
            if (!data.path("valid").asBoolean(false)) {
                return null;
            }
            String sub = data.path("sub").asText(null);
            return sub == null || sub.isBlank() ? null : sub;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Exception e) {
            log.warn("身份验签调用失败: {}", e.getMessage());
            return null;
        }
    }

    // 解码 token payload 的 exp（epoch 秒）以确定缓存有效期；解析失败返回 0（不缓存）
    private long decodeExpiresAt(String token) {
        try {
            String[] parts = token.split("\\.");
            if (parts.length != 3) {
                return 0;
            }
            return mapper.readTree(DECODER.decode(parts[1])).path("exp").asLong(0);
        } catch (Exception e) {
            return 0;
        }
    }

    private static long ttlNanos(long expiresAtEpochSeconds) {
        long seconds = expiresAtEpochSeconds - Instant.now().getEpochSecond();
        return seconds > 0 ? TimeUnit.SECONDS.toNanos(seconds) : 0;
    }

    /** 缓存条目：用户标识与 token 过期时刻。 */
    private record CachedIdentity(String sub, long expiresAtEpochSeconds) {
    }
}