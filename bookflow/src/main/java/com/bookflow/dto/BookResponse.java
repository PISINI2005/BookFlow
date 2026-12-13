package com.bookflow.dto;

import java.time.LocalDateTime;

import com.bookflow.entity.Book;

/**
 * API representation of a book.
 *
 * <p>Controllers return DTOs (never JPA entities) so the JSON contract
 * stays stable even if the entity evolves.</p>
 *
 * <p>Reading-progress fields are normalized here: {@code lastReadPage}
 * is null when no usable page was saved and is clamped to the book's
 * page count otherwise, and {@code readingProgress} is the matching
 * 0..1 fraction — a stale stored page can never produce a nonsensical
 * value for clients.</p>
 */
public record BookResponse(
        Long id,
        String title,
        String originalFileName,
        int pageCount,
        long fileSizeBytes,
        LocalDateTime createdAt,
        boolean favorite,
        LocalDateTime lastOpenedAt,
        double readingProgress,
        Integer lastReadPage,
        LocalDateTime lastReadAt) {

    /** Maps a JPA entity to its API representation. */
    public static BookResponse from(Book book) {
        return new BookResponse(
                book.getId(),
                book.getTitle(),
                book.getOriginalFileName(),
                book.getPageCount(),
                book.getFileSizeBytes(),
                book.getCreatedAt(),
                book.isFavorite(),
                book.getLastOpenedAt(),
                book.readingProgress(),
                book.normalizedLastReadPage(),
                book.getLastReadAt());
    }
}
