package com.bookflow.desktop;

import java.time.LocalDateTime;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * Desktop-side mirror of the backend's BookmarkResponse DTO.
 * {@code pageNumber} is 1-based, matching the reader UI.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record BookmarkInfo(
        Long id,
        Long bookId,
        int pageNumber,
        LocalDateTime createdAt) {
}
