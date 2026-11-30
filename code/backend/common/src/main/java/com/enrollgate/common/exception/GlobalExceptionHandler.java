package com.enrollgate.common.exception;

import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/**
 * 모든 오류를 공통 에러 포맷으로 응답한다. {@link ResponseEntityExceptionHandler}를 상속해, Spring MVC가 던지는
 * 클라이언트 오류(깨진 JSON, 타입이 맞지 않는 경로변수, 없는 경로, 지원하지 않는 메서드 등)가 마지막의
 * {@code Exception} 핸들러에 걸려 500이 되지 않게 한다.
 */
@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<ErrorResponse> handleBusinessException(BusinessException ex) {
        return ResponseEntity.status(ex.getStatus())
                .body(ErrorResponse.of(ex.getErrorCode(), ex.getMessage()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ErrorResponse> handleIllegalArgument(IllegalArgumentException ex) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ErrorResponse.of("INVALID_REQUEST", ex.getMessage()));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorResponse> handleUnexpected(Exception ex) {
        log.error("처리되지 않은 예외 발생", ex);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(ErrorResponse.of("INTERNAL_ERROR", "서버 오류가 발생했습니다."));
    }

    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(
            MethodArgumentNotValidException ex, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        String message = ex.getBindingResult().getFieldErrors().stream()
                .map(e -> e.getField() + ": " + e.getDefaultMessage())
                .collect(Collectors.joining(", "));
        return handleExceptionInternal(ex, ErrorResponse.of("VALIDATION_ERROR", message), headers, status, request);
    }

    /** Spring MVC가 정한 상태 코드는 유지하고 본문만 공통 에러 포맷으로 바꾼다. */
    @Override
    protected ResponseEntity<Object> handleExceptionInternal(
            Exception ex, Object body, HttpHeaders headers, HttpStatusCode statusCode, WebRequest request) {
        ErrorResponse error = body instanceof ErrorResponse prepared ? prepared : describe(ex, statusCode);
        return super.handleExceptionInternal(ex, error, headers, statusCode, request);
    }

    private ErrorResponse describe(Exception ex, HttpStatusCode statusCode) {
        if (statusCode.is5xxServerError()) {
            log.error("처리되지 않은 예외 발생", ex);
            return ErrorResponse.of("INTERNAL_ERROR", "서버 오류가 발생했습니다.");
        }
        return switch (statusCode.value()) {
            case 400 -> ErrorResponse.of("INVALID_REQUEST", "요청 형식이 올바르지 않습니다.");
            case 404 -> ErrorResponse.of("NOT_FOUND", "존재하지 않는 경로입니다.");
            case 405 -> ErrorResponse.of("METHOD_NOT_ALLOWED", "지원하지 않는 HTTP 메서드입니다.");
            case 415 -> ErrorResponse.of("UNSUPPORTED_MEDIA_TYPE", "지원하지 않는 Content-Type입니다.");
            default -> ErrorResponse.of("REQUEST_FAILED", "요청을 처리할 수 없습니다.");
        };
    }
}
