package com.bookflow.dto;

import java.time.LocalDateTime;

import com.bookflow.entity.Bookmark;

/**
 * API representation of a bookmark.
 */
public record BookmarkResponse(
        Long id,
        Long bookId,
        int pageNumber,
        LocalDateTime createdAt) {

    /** Maps a JPA entity to its API representation. */
    public static BookmarkResponse from(Bookmark bookmark) {
        return new BookmarkResponse(
                bookmark.getId(),
                bookmark.getBook().getId(),
                bookmark.getPageNumber(),
                bookmark.getCreatedAt());
    }
}
