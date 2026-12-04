package cn.kong.eon.web;

import cn.kong.eon.web.RequestIdFilter;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.context.request.async.AsyncRequestTimeoutException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/**
 * 全局错误转换：所有失败都返回 {code,message,request_id}，且显式声明 JSON。
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(ApiException.class)
    public ResponseEntity<ErrorResponse> handleApi(ApiException e, HttpServletRequest request) {
        log.warn("接口错误 code={} message={}", e.code(), e.getMessage());
        return response(e.status(), e.code(), e.getMessage(), request);
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class,
            MissingServletRequestParameterException.class, MethodArgumentTypeMismatchException.class,
            IllegalArgumentException.class})
    public ResponseEntity<ErrorResponse> handleBadRequest(Exception e, HttpServletRequest request) {
        String message = e instanceof MethodArgumentNotValidException invalid
                ? invalid.getBindingResult().getFieldErrors().stream()
                    .findFirst()
                    .map(err -> err.getField() + " " + err.getDefaultMessage())
                    .orElse("请求参数不合法")
                : e.getMessage();
        log.warn("请求参数错误: {}", message);
        return response(HttpStatus.BAD_REQUEST, "bad_request", message, request);
    }

    @ExceptionHandler(org.springframework.web.multipart.MaxUploadSizeExceededException.class)
    public ResponseEntity<ErrorResponse> handleUploadTooLarge(Exception e, HttpServletRequest request) {
        log.warn("上传超过 multipart 限额: {}", e.getMessage());
        return response(HttpStatus.PAYLOAD_TOO_LARGE, "payload_too_large", "上传超过大小上限", request);
    }

    /** SSE 连接已断开时 Spring 会抛这些异常；此时响应不可写，只记录调试日志。 */
    @ExceptionHandler({AsyncRequestNotUsableException.class, AsyncRequestTimeoutException.class})
    public void handleAsyncDisconnect(Exception e) {
        log.debug("异步响应已结束（客户端断开或超时）: {}", e.getMessage());
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorResponse> handleUnexpected(Exception e, HttpServletRequest request) {
        log.error("未预期异常", e);
        return response(HttpStatus.INTERNAL_SERVER_ERROR, "internal_error", "服务内部错误", request);
    }

    private ResponseEntity<ErrorResponse> response(HttpStatus status, String code, String message,
                                                   HttpServletRequest request) {
        return ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_JSON)
                .body(new ErrorResponse(code, message, RequestIdFilter.current(request)));
    }
}
