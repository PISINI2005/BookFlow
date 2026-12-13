package com.bookflow.dto;

/**
 * Incoming request to save reading progress for a book.
 * {@code pageNumber} is the 1-based page the user is currently on;
 * validation happens in the service layer.
 */
public record UpdateReadingProgressRequest(Integer pageNumber) {
}
