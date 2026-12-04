package cn.kong.eon.web;

import cn.kong.eon.identity.IdentityVerifier;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.regex.Pattern;

/**
 * 请求身份解析：从 Authorization Bearer 取 identity token，验签后的 sub 作为用户标识。
 * token 由 eon-scan 在扫码关注后签发，验签通过即证明已扫码；缺失或无效统一拒绝并提示扫码。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class UserIdentityFilter extends OncePerRequestFilter {

    public static final String USER_ID_ATTRIBUTE = "eon.identity.userId";

    private static final String AUTH_HEADER = "Authorization";
    private static final String BEARER_PREFIX = "Bearer ";
    // sub 会作为记忆目录名使用，只允许 URL 安全字符，杜绝路径分隔符与点
    private static final Pattern SUB_PATTERN = Pattern.compile("[A-Za-z0-9_-]{1,64}");

    private final ObjectMapper mapper;
    private final IdentityVerifier verifier;

    public UserIdentityFilter(ObjectMapper mapper, IdentityVerifier verifier) {
        this.mapper = mapper;
        this.verifier = verifier;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        return "OPTIONS".equalsIgnoreCase(request.getMethod())
                || path.equals("/api/v1/health")
                || path.equals("/error");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        String token = bearerToken(request);
        if (token == null) {
            writeError(request, response, "scan_required", "缺少身份凭证");
            return;
        }
        String sub = verifier.verify(token);
        if (sub == null) {
            writeError(request, response, "scan_required", "尚未完成扫码确认或凭证已失效");
            return;
        }
        if (!SUB_PATTERN.matcher(sub).matches()) {
            writeError(request, response, "scan_required", "身份标识格式无效");
            return;
        }
        request.setAttribute(USER_ID_ATTRIBUTE, sub);
        chain.doFilter(request, response);
    }

    private static String bearerToken(HttpServletRequest request) {
        String header = request.getHeader(AUTH_HEADER);
        if (header == null || !header.regionMatches(true, 0, BEARER_PREFIX, 0, BEARER_PREFIX.length())) {
            return null;
        }
        String token = header.substring(BEARER_PREFIX.length()).trim();
        return token.isEmpty() ? null : token;
    }

    private void writeError(HttpServletRequest request, HttpServletResponse response,
                            String code, String message) throws IOException {
        response.setStatus(HttpStatus.UNAUTHORIZED.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        mapper.writeValue(response.getOutputStream(),
                new ErrorResponse(code, message, RequestIdFilter.current(request)));
    }
}