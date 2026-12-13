package com.bookflow.desktop;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;

import org.junit.jupiter.api.Test;

/**
 * Desktop-side reading-progress logic: clamping invalid saved pages,
 * deriving progress for older backends, and Continue Reading membership.
 * Pure value logic — no JavaFX toolkit needed.
 */
class BookInfoProgressTest {

    private BookInfo book(Integer lastReadPage, Double readingProgress, int pageCount) {
        return new BookInfo(1L, "Title", "title.pdf", pageCount, 1000L,
                LocalDateTime.of(2026, 1, 1, 10, 0), readingProgress, false,
                null, lastReadPage, null);
    }

    @Test
    void restoreClampsSavedPageIntoDocument() {
        assertThat(book(5, null, 10).restorePageIndex(10)).isEqualTo(4);
        assertThat(book(99, null, 10).restorePageIndex(10)).isEqualTo(9);
        assertThat(book(1, null, 10).restorePageIndex(10)).isEqualTo(0);
    }

    @Test
    void restoreFallsBackToFirstPageForMissingOrInvalidSavedPage() {
        assertThat(book(null, null, 10).restorePageIndex(10)).isEqualTo(0);
        assertThat(book(0, null, 10).restorePageIndex(10)).isEqualTo(0);
        assertThat(book(-3, null, 10).restorePageIndex(10)).isEqualTo(0);
        assertThat(book(5, null, 10).restorePageIndex(0)).isEqualTo(0);
    }

    @Test
    void progressFallsBackToSavedPageAndClamps() {
        assertThat(book(5, null, 10).progressOrZero()).isEqualTo(0.5);
        assertThat(book(50, null, 10).progressOrZero()).isEqualTo(1.0);
        assertThat(book(null, null, 10).progressOrZero()).isEqualTo(0.0);
        assertThat(book(5, 2.5, 10).progressOrZero()).isEqualTo(1.0);
        assertThat(book(5, -1.0, 10).progressOrZero()).isEqualTo(0.0);
    }

    @Test
    void continueReadingMembershipExcludesCompletedAndUnstarted() {
        assertThat(book(5, null, 10).hasSavedProgress()).isTrue();
        assertThat(book(10, null, 10).hasSavedProgress()).isFalse();
        assertThat(book(99, null, 10).hasSavedProgress()).isFalse();
        assertThat(book(10, null, 10).isCompleted()).isTrue();
        assertThat(book(null, null, 10).hasSavedProgress()).isFalse();
        assertThat(book(0, null, 10).hasSavedProgress()).isFalse();
    }
}
