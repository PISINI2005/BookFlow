package com.bookflow.repository;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

import com.bookflow.entity.Bookmark;

/**
 * Spring Data JPA repository for {@link Bookmark}.
 */
public interface BookmarkRepository extends JpaRepository<Bookmark, Long> {

    /** All bookmarks of one book, in page order — used by the reader panel. */
    List<Bookmark> findByBookIdOrderByPageNumberAsc(Long bookId);

    /** The bookmark on a specific page of a book, if one exists. */
    Optional<Bookmark> findByBookIdAndPageNumber(Long bookId, int pageNumber);
}
