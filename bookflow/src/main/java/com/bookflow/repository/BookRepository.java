package com.bookflow.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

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
}
