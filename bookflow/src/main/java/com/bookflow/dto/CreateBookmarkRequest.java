package com.bookflow.dto;

/**
 * Incoming request to bookmark a page of a book.
 * {@code pageNumber} is 1-based; validation happens in the service layer.
 */
public record CreateBookmarkRequest(Integer pageNumber) {
}
