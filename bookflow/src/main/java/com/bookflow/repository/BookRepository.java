package com.bookflow.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import com.bookflow.entity.Book;

/**
 * Spring Data JPA repository for {@link Book}.
 *
 * <p>Spring generates the implementation at runtime — no boilerplate SQL
 * needed for basic create / read / delete operations.</p>
 */
public interface BookRepository extends JpaRepository<Book, Long> {

    /** All books, newest first — used for the library list view. */
    List<Book> findAllByOrderByCreatedAtDesc();

    /** Favorite books only, newest first — used for the Favorites view. */
    List<Book> findByIsFavoriteTrueOrderByCreatedAtDesc();

    /** Books that have been opened at least once, most recently opened first. */
    List<Book> findByLastOpenedAtIsNotNullOrderByLastOpenedAtDesc();

    /**
     * "Continue Reading": books with saved progress that is not finished
     * yet, most recently read first. A book is excluded when it was never
     * started (null/non-positive saved page), already completed (saved
     * page reached the page count), or has been deleted (no row remains).
     * Ordering falls back to last-opened time for rows saved before
     * {@code lastReadAt} was tracked.
     */
    @Query("SELECT b FROM Book b WHERE b.lastReadPage IS NOT NULL AND b.lastReadPage > 0 "
            + "AND b.lastReadPage < b.pageCount "
            + "ORDER BY COALESCE(b.lastReadAt, b.lastOpenedAt) DESC")
    List<Book> findContinueReadingBooks();
}
