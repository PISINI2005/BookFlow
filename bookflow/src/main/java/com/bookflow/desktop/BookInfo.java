package com.bookflow.desktop;

import java.time.LocalDateTime;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * Desktop-side mirror of the backend's BookResponse DTO, including the
 * persisted reading-progress fields ({@code readingProgress},
 * {@code lastReadPage}, {@code lastReadAt}).
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record BookInfo(
        Long id,
        String title,
        String originalFileName,
        int pageCount,
        long fileSizeBytes,
        LocalDateTime createdAt,
        Double readingProgress,
        boolean favorite,
        LocalDateTime lastOpenedAt,
        Integer lastReadPage,
        LocalDateTime lastReadAt) {

    /**
     * Reading progress normalized to 0..1. Falls back to deriving it from
     * {@code lastReadPage}/{@code pageCount} when the backend did not send
     * an explicit fraction (older backend), and treats an unusable saved
     * page as "not started".
     */
    public double progressOrZero() {
        if (readingProgress != null) {
            return Math.max(0.0, Math.min(1.0, readingProgress));
        }
        Integer normalized = normalizedLastReadPage();
        if (normalized == null || pageCount <= 0) {
            return 0.0;
        }
        return (double) normalized / pageCount;
    }

    /**
     * The saved page made safe to use: null when nothing usable was saved,
     * otherwise clamped into {@code 1..pageCount}.
     */
    public Integer normalizedLastReadPage() {
        if (lastReadPage == null || lastReadPage < 1 || pageCount <= 0) {
            return null;
        }
        return Math.min(lastReadPage, pageCount);
    }

    /**
     * 0-based page index to restore in the reader for a document with
     * {@code totalPages} pages: the saved page clamped into range, or the
     * first page when nothing usable was saved.
     */
    public int restorePageIndex(int totalPages) {
        if (totalPages <= 0) {
            return 0;
        }
        if (lastReadPage == null || lastReadPage < 1) {
            return 0;
        }
        return Math.min(lastReadPage - 1, totalPages - 1);
    }

    /** True when the book was finished (saved progress reached the last page). */
    public boolean isCompleted() {
        return progressOrZero() >= 1.0;
    }

    /** True when progress was saved but the book is not finished yet ("Continue Reading"). */
    public boolean hasSavedProgress() {
        double progress = progressOrZero();
        return progress > 0.0 && progress < 1.0;
    }
}
