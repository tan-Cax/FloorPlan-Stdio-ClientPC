package com.example.clientpc.common;

import org.springframework.http.HttpStatus;

public class LocalApiException extends RuntimeException {

    private final HttpStatus status;

    public LocalApiException(HttpStatus status, String message) {
        super(message);
        this.status = status;
    }

    public HttpStatus getStatus() {
        return status;
    }

    public static LocalApiException badRequest(String message) {
        return new LocalApiException(HttpStatus.BAD_REQUEST, message);
    }

    public static LocalApiException unauthorized(String message) {
        return new LocalApiException(HttpStatus.UNAUTHORIZED, message);
    }

    public static LocalApiException notFound(String message) {
        return new LocalApiException(HttpStatus.NOT_FOUND, message);
    }

    public static LocalApiException serviceUnavailable(String message) {
        return new LocalApiException(HttpStatus.SERVICE_UNAVAILABLE, message);
    }

    public static LocalApiException payloadTooLarge(String message) {
        return new LocalApiException(HttpStatus.PAYLOAD_TOO_LARGE, message);
    }
}
