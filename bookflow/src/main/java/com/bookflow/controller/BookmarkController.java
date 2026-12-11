package com.bookflow.controller;

import java.net.URI;
import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.UriComponentsBuilder;

import com.bookflow.dto.BookmarkResponse;
import com.bookflow.dto.CreateBookmarkRequest;
import com.bookflow.entity.Bookmark;
import com.bookflow.service.BookmarkService;

/**
 * REST API for bookmarks of a book. Thin layer over {@link BookmarkService}.
 *
 * <p>Base path: {@code /api/books/{bookId}/bookmarks}</p>
 */
@RestController
@RequestMapping("/api/books/{bookId}/bookmarks")
public class BookmarkController {

    private final BookmarkService bookmarkService;

    public BookmarkController(BookmarkService bookmarkService) {
        this.bookmarkService = bookmarkService;
    }

    /**
     * Creates a bookmark for a page of the book.
     * <p>POST /api/books/{bookId}/bookmarks → 201 Created with the bookmark JSON</p>
     */
    @PostMapping
    public ResponseEntity<BookmarkResponse> createBookmark(@PathVariable Long bookId,
            @RequestBody CreateBookmarkRequest request, UriComponentsBuilder uriBuilder) {
        Bookmark saved = bookmarkService.createBookmark(bookId, request.pageNumber());
        URI location = uriBuilder.path("/api/books/{bookId}/bookmarks/{id}")
                .buildAndExpand(bookId, saved.getId()).toUri();
        return ResponseEntity.created(location).body(BookmarkResponse.from(saved));
    }

    /** Lists the book's bookmarks in page order. GET /api/books/{bookId}/bookmarks */
    @GetMapping
    public List<BookmarkResponse> listBookmarks(@PathVariable Long bookId) {
        return bookmarkService.listBookmarks(bookId).stream()
                .map(BookmarkResponse::from)
                .toList();
    }

    /** Deletes one bookmark. DELETE /api/books/{bookId}/bookmarks/{bookmarkId} → 204 No Content */
    @DeleteMapping("/{bookmarkId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteBookmark(@PathVariable Long bookId, @PathVariable Long bookmarkId) {
        bookmarkService.deleteBookmark(bookId, bookmarkId);
    }
}
