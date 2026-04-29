package com.allwage.clockin.controller;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Consistent response envelope for all API endpoints.
 *
 * Successful responses: { "data": { ... }, "error": null }
 * Error responses: { "data": null, "error": { "code": "...", "message": "..." } }
 *
 * Using a consistent envelope means clients always know where to look
 * for data vs. error information, regardless of the endpoint.
 */
@JsonInclude(JsonInclude.Include.ALWAYS)
public record ApiResponse<T>(T data, ApiError error) {

    public static <T> ApiResponse<T> success(T data) {
        return new ApiResponse<>(data, null);
    }

    public static <T> ApiResponse<T> error(String code, String message) {
        return new ApiResponse<>(null, new ApiError(code, message));
    }

    public record ApiError(String code, String message) {}
}
