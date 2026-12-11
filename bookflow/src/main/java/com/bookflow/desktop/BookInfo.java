package com.bookflow.desktop;

import java.time.LocalDateTime;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * Desktop-side mirror of the backend's BookResponse DTO.
 * {@code readingProgress} is not served by the Phase 1 API yet — it is
 * parsed when present (Phase 3) and treated as 0 until then.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record BookInfo(
        Long id,
        String title,
        String originalFileName,
        int pageCount,
        long fileSizeBytes,
        LocalDateTime createdAt,
        Double readingProgress) {

    /** Reading progress normalized to the 0..1 range the UI expects. */
    public double progressOrZero() {
        if (readingProgress == null) {
            return 0.0;
        }
        return Math.max(0.0, Math.min(1.0, readingProgress));
    }
}
