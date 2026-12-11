package com.bookflow.desktop;

import java.time.format.DateTimeFormatter;
import java.util.function.Consumer;

import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.control.OverrunStyle;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.Cursor;

/**
 * One book tile in the library grid: cover initial, title, page count,
 * date added, and reading progress.
 */
public class BookCard extends VBox {

    private static final DateTimeFormatter DATE_FORMAT = DateTimeFormatter.ofPattern("d MMM yyyy");

    private final BookInfo book;
    private Consumer<BookInfo> onClicked;

    public BookCard(BookInfo book) {
        this.book = book;
        setPrefWidth(190);
        setPrefHeight(258);
        setSpacing(8);
        setCursor(Cursor.HAND);
        getStyleClass().add("book-card");

        // Cover area with the book's initial letter.
        Label initial = new Label(book.title() == null || book.title().isBlank()
                ? "?" : book.title().trim().substring(0, 1).toUpperCase());
        initial.getStyleClass().add("cover-initial");
        StackPane cover = new StackPane(initial);
        cover.setPrefHeight(104);
        cover.getStyleClass().add("book-cover");

        Label title = new Label(book.title());
        title.setWrapText(true);
        title.setMaxHeight(42);
        title.setTextOverrun(OverrunStyle.ELLIPSIS);
        title.getStyleClass().add("book-title");
        Tooltip.install(title, new Tooltip(book.title()));

        Label meta = new Label(book.pageCount() == 1 ? "1 page" : book.pageCount() + " pages");
        meta.getStyleClass().add("book-meta");

        Label added = new Label("Added " + (book.createdAt() == null ? "—" : book.createdAt().format(DATE_FORMAT)));
        added.getStyleClass().add("book-meta");

        double progress = book.progressOrZero();
        ProgressBar progressBar = new ProgressBar(progress);
        progressBar.setMaxWidth(Double.MAX_VALUE);
        progressBar.getStyleClass().add("book-progress");

        Label progressLabel = new Label(progress <= 0.0
                ? "Not started"
                : Math.round(progress * 100) + "% read");
        progressLabel.getStyleClass().add("book-meta");

        getChildren().addAll(cover, title, meta, added, progressBar, progressLabel);
        setAlignment(Pos.TOP_LEFT);

        setOnMouseClicked(event -> {
            if (onClicked != null) {
                onClicked.accept(book);
            }
        });
    }

    public BookInfo getBook() {
        return book;
    }

    public void setOnBookClicked(Consumer<BookInfo> handler) {
        this.onClicked = handler;
    }

    /** Toggles the highlighted border used for the currently selected book. */
    public void setSelected(boolean selected) {
        if (selected) {
            if (!getStyleClass().contains("selected")) {
                getStyleClass().add("selected");
            }
        } else {
            getStyleClass().remove("selected");
        }
    }
}
