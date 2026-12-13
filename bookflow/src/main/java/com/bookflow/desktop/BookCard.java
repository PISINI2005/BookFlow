package com.bookflow.desktop;

import java.time.format.DateTimeFormatter;
import java.util.function.Consumer;

import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.geometry.Side;
import javafx.scene.control.Button;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.MenuItem;
import javafx.scene.control.OverrunStyle;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.Tooltip;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.input.MouseEvent;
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
    private Consumer<BookInfo> onDeleteRequested;
    private Consumer<BookInfo> onFavoriteToggled;
    private final Label initialLabel;
    private final ImageView coverImage = new ImageView();
    private final Button menuButton = new Button("⋮");
    private final ToggleButton favoriteButton = new ToggleButton("☆");

    public BookCard(BookInfo book) {
        this.book = book;
        setPrefWidth(190);
        setPrefHeight(258);
        setSpacing(8);
        setCursor(Cursor.HAND);
        getStyleClass().add("book-card");

        // Cover area: the generated first-page thumbnail when available,
        // otherwise the book's initial letter as the default cover.
        initialLabel = new Label(book.title() == null || book.title().isBlank()
                ? "?" : book.title().trim().substring(0, 1).toUpperCase());
        initialLabel.getStyleClass().add("cover-initial");

        coverImage.setPreserveRatio(true);
        coverImage.setSmooth(true);
        coverImage.setFitWidth(150);
        coverImage.setFitHeight(96);
        coverImage.setVisible(false);
        coverImage.setManaged(false);

        // Three-dot menu: opens a context menu with the delete option.
        menuButton.getStyleClass().add("card-menu");
        menuButton.setTooltip(new Tooltip("Delete book"));
        ContextMenu menu = new ContextMenu();
        MenuItem deleteItem = new MenuItem("Delete book…");
        deleteItem.setOnAction(event -> {
            if (onDeleteRequested != null) {
                onDeleteRequested.accept(book);
            }
        });
        menu.getItems().add(deleteItem);
        menuButton.setOnAction(event -> menu.show(menuButton, Side.BOTTOM, 0, 0));
        // Opening the menu must not also open the book via the card's click handler.
        menuButton.addEventFilter(MouseEvent.MOUSE_CLICKED, MouseEvent::consume);

        // Favorite star (top-left of the cover). The visual state only
        // changes once the backend confirms (see LibraryView), so this
        // button reverts itself until then.
        favoriteButton.getStyleClass().add("card-favorite");
        favoriteButton.setSelected(book.favorite());
        favoriteButton.setText(book.favorite() ? "★" : "☆");
        favoriteButton.setTooltip(new Tooltip(book.favorite() ? "Remove from favorites" : "Add to favorites"));
        favoriteButton.setOnAction(event -> {
            // Undo the immediate visual flip; LibraryView re-renders the
            // card from the backend-confirmed state.
            favoriteButton.setSelected(book.favorite());
            favoriteButton.setText(book.favorite() ? "★" : "☆");
            if (onFavoriteToggled != null) {
                onFavoriteToggled.accept(book);
            }
        });
        favoriteButton.addEventFilter(MouseEvent.MOUSE_CLICKED, MouseEvent::consume);

        StackPane cover = new StackPane(initialLabel, coverImage, menuButton, favoriteButton);
        cover.setPrefHeight(104);
        cover.getStyleClass().add("book-cover");
        StackPane.setAlignment(menuButton, Pos.TOP_RIGHT);
        StackPane.setMargin(menuButton, new Insets(8, 8, 0, 0));
        StackPane.setAlignment(favoriteButton, Pos.TOP_LEFT);
        StackPane.setMargin(favoriteButton, new Insets(8, 0, 0, 8));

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

        // Percentage (+ page position / completion) under the bar. Reads
        // persisted progress, so it stays correct across restarts.
        String progressText;
        if (progress >= 1.0) {
            progressText = "Completed · 100% read";
        } else if (progress <= 0.0) {
            progressText = "Not started";
        } else if (book.normalizedLastReadPage() != null && book.pageCount() > 0) {
            progressText = Math.round(progress * 100) + "% read · Page "
                    + book.normalizedLastReadPage() + " of " + book.pageCount();
        } else {
            progressText = Math.round(progress * 100) + "% read";
        }
        Label progressLabel = new Label(progressText);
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

    public void setOnDeleteRequested(Consumer<BookInfo> handler) {
        this.onDeleteRequested = handler;
    }

    public void setOnFavoriteToggled(Consumer<BookInfo> handler) {
        this.onFavoriteToggled = handler;
    }

    /** Reflects the backend-confirmed favorite state (filled/empty star). */
    public void setFavorite(boolean favorite) {
        favoriteButton.setSelected(favorite);
        favoriteButton.setText(favorite ? "★" : "☆");
        favoriteButton.setTooltip(new Tooltip(favorite ? "Remove from favorites" : "Add to favorites"));
    }

    /** Disables the star while a favorite toggle for this book is in flight. */
    public void setFavoriteInProgress(boolean inProgress) {
        favoriteButton.setDisable(inProgress);
    }

    /** Disables the delete menu while a delete request for this book is in flight. */
    public void setDeleteInProgress(boolean inProgress) {
        menuButton.setDisable(inProgress);
    }

    /** Shows the generated cover thumbnail, replacing the initial-letter default. */
    public void setCoverImage(Image image) {
        if (image == null) {
            return;
        }
        coverImage.setImage(image);
        coverImage.setVisible(true);
        coverImage.setManaged(true);
        initialLabel.setVisible(false);
        initialLabel.setManaged(false);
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
