package com.baskettwin.common;

import jakarta.servlet.http.HttpServletRequest;
import java.util.*;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.*;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestControllerAdvice
public class ApiErrors {
  public record ErrorBody(int status, String message, String correlationId) {}

  @ExceptionHandler(ResponseStatusException.class)
  ResponseEntity<ErrorBody> status(ResponseStatusException e, HttpServletRequest r) {
    return ResponseEntity.status(e.getStatusCode())
        .body(
            new ErrorBody(
                e.getStatusCode().value(),
                e.getReason(),
                r.getAttribute("correlationId").toString()));
  }

  @ExceptionHandler({
    MethodArgumentNotValidException.class,
    org.springframework.http.converter.HttpMessageNotReadableException.class,
    IllegalArgumentException.class,
    org.springframework.web.multipart.MaxUploadSizeExceededException.class
  })
  ResponseEntity<ErrorBody> invalid(Exception e, HttpServletRequest r) {
    String message =
        e instanceof MethodArgumentNotValidException v
            ? v.getBindingResult().getFieldErrors().stream()
                .map(f -> f.getField() + ": " + f.getDefaultMessage())
                .findFirst()
                .orElse("Invalid input")
            : "Invalid input or upload. Check the values and try again.";
    return ResponseEntity.badRequest()
        .body(new ErrorBody(400, message, Objects.toString(r.getAttribute("correlationId"), "")));
  }

  @ExceptionHandler(DataIntegrityViolationException.class)
  ResponseEntity<ErrorBody> conflict(Exception e, HttpServletRequest r) {
    return ResponseEntity.status(409)
        .body(
            new ErrorBody(
                409,
                "Conflicting record. Reload and try again.",
                Objects.toString(r.getAttribute("correlationId"), "")));
  }
}
