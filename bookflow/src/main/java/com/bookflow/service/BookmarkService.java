package com.bookflow.service;

import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.bookflow.entity.Book;
import com.bookflow.entity.Bookmark;
import com.bookflow.repository.BookRepository;
import com.bookflow.repository.BookmarkRepository;

import jakarta.persistence.EntityNotFoundException;

/**
 * Business logic for bookmarks: creating, listing, and deleting the
 * bookmarks that belong to a book.
 */
@Service
public class BookmarkService {

    private final BookmarkRepository bookmarkRepository;
    private final BookRepository bookRepository;

    public BookmarkService(BookmarkRepository bookmarkRepository, BookRepository bookRepository) {
        this.bookmarkRepository = bookmarkRepository;
        this.bookRepository = bookRepository;
    }

    /**
     * Bookmarks a page of a book.
     *
     * @throws EntityNotFoundException    if the book does not exist (HTTP 404)
     * @throws IllegalArgumentException   if the page number is invalid, beyond the
     *                                    book's page count, or already bookmarked (HTTP 400)
     */
    @Transactional
    public Bookmark createBookmark(Long bookId, Integer pageNumber) {
        Book book = getBookOrThrow(bookId);
        int validatedPage = validatePageNumber(pageNumber, book);

        if (bookmarkRepository.findByBookIdAndPageNumber(bookId, validatedPage).isPresent()) {
            throw new IllegalArgumentException("Page " + validatedPage + " is already bookmarked.");
        }

        Bookmark bookmark = new Bookmark();
        bookmark.setBook(book);
        bookmark.setPageNumber(validatedPage);
        return bookmarkRepository.save(bookmark);
    }

    /**
     * Lists a book's bookmarks in page order.
     *
     * @throws EntityNotFoundException if the book does not exist (HTTP 404)
     */
    @Transactional(readOnly = true)
    public List<Bookmark> listBookmarks(Long bookId) {
        getBookOrThrow(bookId);
        return bookmarkRepository.findByBookIdOrderByPageNumberAsc(bookId);
    }

    /**
     * Deletes one bookmark of a book.
     *
     * @throws EntityNotFoundException if the book or bookmark does not exist,
     *                                 or the bookmark belongs to another book (HTTP 404)
     */
    @Transactional
    public void deleteBookmark(Long bookId, Long bookmarkId) {
        getBookOrThrow(bookId);

        Bookmark bookmark = bookmarkRepository.findById(bookmarkId)
                .filter(candidate -> candidate.getBook().getId().equals(bookId))
                .orElseThrow(() -> new EntityNotFoundException(
                        "Bookmark not found with id: " + bookmarkId + " for book: " + bookId));

        bookmarkRepository.delete(bookmark);
    }

    private Book getBookOrThrow(Long bookId) {
        return bookRepository.findById(bookId)
                .orElseThrow(() -> new EntityNotFoundException("Book not found with id: " + bookId));
    }

    private int validatePageNumber(Integer pageNumber, Book book) {
        if (pageNumber == null || pageNumber < 1) {
            throw new IllegalArgumentException("Page number must be at least 1.");
        }
        if (pageNumber > book.getPageCount()) {
            throw new IllegalArgumentException(
                    "Page number " + pageNumber + " exceeds the book's page count (" + book.getPageCount() + ").");
        }
        return pageNumber;
    }
}
