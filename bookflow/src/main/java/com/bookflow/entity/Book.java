package com.bookflow.entity;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.OneToMany;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;

/**
 * A single imported PDF book.
 *
 * <p>Only metadata lives in SQLite. The PDF binary itself is stored on the
 * local filesystem (see {@code com.bookflow.storage.LocalFileStorage}).</p>
 */
@Entity
@Table(name = "books")
public class Book {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** Display title: taken from PDF metadata when available, otherwise the file name. */
    @Column(nullable = false, length = 512)
    private String title;

    /** Original file name as uploaded by the user, e.g. "clean-code.pdf". */
    @Column(name = "original_file_name", nullable = false, length = 512)
    private String originalFileName;

    /**
     * File name under which the PDF is stored on disk (a UUID + ".pdf").
     * Keeping this separate from the original name avoids collisions and
     * path-traversal problems with user-supplied names.
     */
    @Column(name = "stored_file_name", nullable = false, unique = true)
    private String storedFileName;

    @Column(name = "page_count", nullable = false)
    private int pageCount;

    @Column(name = "file_size_bytes", nullable = false)
    private long fileSizeBytes;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    /**
     * Whether the user has marked this book as a favorite. Persisted so it
     * survives application restarts.
     */
    @Column(name = "is_favorite", nullable = false)
    private boolean isFavorite;

    /**
     * Timestamp of when the book was last opened for reading. Null for books
     * that have never been opened. Updated on every open.
     */
    @Column(name = "last_opened_at")
    private LocalDateTime lastOpenedAt;

    /**
     * Last page the user was reading, 1-based. Null when the book has
     * never been read (or progress was never saved). May hold stale
     * values (e.g. beyond the current page count) if the stored PDF was
     * replaced since — always read it through
     * {@link #normalizedLastReadPage()} / {@link #restorePageNumber()}.
     */
    @Column(name = "last_read_page")
    private Integer lastReadPage;

    /**
     * When {@link #lastReadPage} was last saved. Null until progress is
     * first saved. Drives the "Continue Reading" ordering (most recently
     * read first); falls back to {@link #lastOpenedAt} when null.
     */
    @Column(name = "last_read_at")
    private LocalDateTime lastReadAt;

    /** Bookmarks pointing at this book; removed automatically with the book. */
    @OneToMany(mappedBy = "book", cascade = CascadeType.ALL, orphanRemoval = true)
    private List<Bookmark> bookmarks = new ArrayList<>();

    /** Called by JPA just before the first INSERT. */
    @PrePersist
    void onCreate() {
        this.createdAt = LocalDateTime.now();
    }

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public String getOriginalFileName() {
        return originalFileName;
    }

    public void setOriginalFileName(String originalFileName) {
        this.originalFileName = originalFileName;
    }

    public String getStoredFileName() {
        return storedFileName;
    }

    public void setStoredFileName(String storedFileName) {
        this.storedFileName = storedFileName;
    }

    public int getPageCount() {
        return pageCount;
    }

    public void setPageCount(int pageCount) {
        this.pageCount = pageCount;
    }

    public long getFileSizeBytes() {
        return fileSizeBytes;
    }

    public void setFileSizeBytes(long fileSizeBytes) {
        this.fileSizeBytes = fileSizeBytes;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }

    public List<Bookmark> getBookmarks() {
        return bookmarks;
    }

    public void setBookmarks(List<Bookmark> bookmarks) {
        this.bookmarks = bookmarks;
    }

    public boolean isFavorite() {
        return isFavorite;
    }

    public void setIsFavorite(boolean isFavorite) {
        this.isFavorite = isFavorite;
    }

    public LocalDateTime getLastOpenedAt() {
        return lastOpenedAt;
    }

    public void setLastOpenedAt(LocalDateTime lastOpenedAt) {
        this.lastOpenedAt = lastOpenedAt;
    }

    public Integer getLastReadPage() {
        return lastReadPage;
    }

    public void setLastReadPage(Integer lastReadPage) {
        this.lastReadPage = lastReadPage;
    }

    public LocalDateTime getLastReadAt() {
        return lastReadAt;
    }

    public void setLastReadAt(LocalDateTime lastReadAt) {
        this.lastReadAt = lastReadAt;
    }

    /**
     * The saved page made safe to use: null when nothing was ever saved
     * (or the stored value is not a usable page number), otherwise
     * clamped into {@code 1..pageCount}.
     */
    public Integer normalizedLastReadPage() {
        if (lastReadPage == null || lastReadPage < 1 || pageCount <= 0) {
            return null;
        }
        return Math.min(lastReadPage, pageCount);
    }

    /** 1-based page to reopen at: the normalized saved page, or 1 when none/invalid. */
    public int restorePageNumber() {
        Integer normalized = normalizedLastReadPage();
        return normalized == null ? 1 : normalized;
    }

    /** Reading progress in {@code 0..1}: 0 when never started, 1 once the last page is reached. */
    public double readingProgress() {
        Integer normalized = normalizedLastReadPage();
        if (normalized == null) {
            return 0.0;
        }
        return (double) normalized / pageCount;
    }

    /** True once a saved page reaches the end of the book. */
    public boolean isCompleted() {
        return readingProgress() >= 1.0;
    }
}
