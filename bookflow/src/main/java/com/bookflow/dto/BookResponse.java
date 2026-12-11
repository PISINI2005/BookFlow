package com.bookflow.dto;

import java.time.LocalDateTime;

import com.bookflow.entity.Book;

/**
 * API representation of a book.
 *
 * <p>Controllers return DTOs (never JPA entities) so the JSON contract
 * stays stable even if the entity evolves.</p>
 */
public record BookResponse(
        Long id,
        String title,
        String originalFileName,
        int pageCount,
        long fileSizeBytes,
        LocalDateTime createdAt) {

    /** Maps a JPA entity to its API representation. */
    public static BookResponse from(Book book) {
        return new BookResponse(
                book.getId(),
                book.getTitle(),
                book.getOriginalFileName(),
                book.getPageCount(),
                book.getFileSizeBytes(),
                book.getCreatedAt());
    }
}
