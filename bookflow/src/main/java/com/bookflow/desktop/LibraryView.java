package com.bookflow.desktop;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import java.util.Optional;

import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.concurrent.Task;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressIndicator;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.image.Image;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;

/**
 * Main BookFlow window content: sidebar (Library / Continue Reading /
 * Favorites / Recent / Settings), header (title, search, sort, import), the book grid, and a
 * status bar showing the selected book.
 *
 * <p>All backend calls run inside JavaFX {@code Task}s so the UI never
 * freezes while waiting on the API.</p>
 */
public class LibraryView {

    private static final String SORT_NEWEST = "Newest first";
    private static final String SORT_OLDEST = "Oldest first";
    private static final String SORT_TITLE_ASC = "Title A-Z";
    private static final String SORT_TITLE_DESC = "Title Z-A";

    private final BookApiClient apiClient;

    private final BorderPane root = new BorderPane();

    // Sidebar
    private final Label backendStatusLabel = new Label("● Checking backend…");

    // Header
    private final Label screenTitle = new Label("My Library");
    private final TextField searchField = new TextField();
    private final ComboBox<String> sortBox = new ComboBox<>();
    private final Node controlsRow;

    // Library content
    private final FlowPane bookGrid = new FlowPane();
    private final Label emptyLabel = new Label("No books yet — import your first PDF to get started.");
    private final ProgressIndicator loadingIndicator = new ProgressIndicator();
    private final Label loadingLabel = new Label("Loading library…");
    private final VBox loadingBox = new VBox(10, loadingIndicator, loadingLabel);
    private final StackPane placeholderContent = new StackPane();
    private final Label placeholderTitle = new Label();
    private final Label placeholderMessage = new Label();

    // Status bar
    private final Label selectedLabel = new Label("No book selected");
    private final Label statusLabel = new Label();
    private final Button openButton = new Button("Open");

    /** Downloaded cover thumbnails by book id (session cache). */
    private final Map<Long, Image> coverCache = new HashMap<>();
    /** Books known to have no cover (404), so we don't refetch on every render. */
    private final Set<Long> coversUnavailable = new HashSet<>();
    /** Books with a delete request currently in flight, to prevent duplicate requests. */
    private final Set<Long> deletingBooks = new HashSet<>();
    /** Books with a favorite toggle currently in flight, to prevent duplicate requests. */
    private final Set<Long> favoritingBooks = new HashSet<>();

    private final List<BookInfo> allBooks = new ArrayList<>();
    private final List<BookCard> visibleCards = new ArrayList<>();
    private BookInfo selectedBook;
    /** Current sidebar section: "Library", "Continue Reading", "Favorites", "Recent", or "Settings". */
    private String currentSection = "Library";
    private boolean readerIsOpen;
    private ReaderView readerView;
    private VBox libraryContent;

    public LibraryView(BookApiClient apiClient) {
        this.apiClient = apiClient;
        this.readerView = new ReaderView(apiClient, this::showLibrary);
        this.readerView.setOnProgressUpdated(this::onReadingProgressSaved);

        root.setLeft(buildSidebar());
        root.setTop(buildHeader());
        root.setCenter(buildCenter());
        root.setBottom(buildStatusBar());

        controlsRow = buildControlsRow();
        ((HBox) root.getTop()).getChildren().setAll(screenTitle, controlsRow);
        HBox.setHgrow(controlsRow, Priority.ALWAYS);

        refreshBooks();
    }

    public BorderPane getRoot() {
        return root;
    }


    // ------------------------------------------------------------------
    // Layout construction
    // ------------------------------------------------------------------

    private Node buildSidebar() {
        Label appTitle = new Label("BookFlow");
        appTitle.getStyleClass().add("app-title");
        Label appSubtitle = new Label("PDF Library");
        appSubtitle.getStyleClass().add("app-subtitle");

        ToggleGroup navGroup = new ToggleGroup();
        ToggleButton libraryBtn = navButton("Library", true, navGroup);
        ToggleButton continueReadingBtn = navButton("Continue Reading", false, navGroup);
        ToggleButton favoritesBtn = navButton("Favorites", false, navGroup);
        ToggleButton recentBtn = navButton("Recent", false, navGroup);
        ToggleButton settingsBtn = navButton("Settings", false, navGroup);

        navGroup.selectedToggleProperty().addListener((observable, oldToggle, newToggle) -> {
            if (newToggle instanceof ToggleButton button) {
                showSection(button.getText());
            }
        });

        backendStatusLabel.getStyleClass().add("backend-status");

        VBox sidebar = new VBox(10, appTitle, appSubtitle, libraryBtn, continueReadingBtn,
                favoritesBtn, recentBtn, settingsBtn);
        sidebar.setPadding(new Insets(24, 16, 16, 16));
        sidebar.getStyleClass().add("sidebar");

        // Pinned to the bottom of the sidebar.
        sidebar.getChildren().add(backendStatusLabel);
        VBox.setVgrow(backendStatusLabel, Priority.ALWAYS);
        backendStatusLabel.setMaxHeight(Double.MAX_VALUE);
        backendStatusLabel.setAlignment(Pos.BOTTOM_LEFT);

        return sidebar;
    }

    private ToggleButton navButton(String text, boolean selected, ToggleGroup group) {
        ToggleButton button = new ToggleButton(text);
        button.setMaxWidth(Double.MAX_VALUE);
        button.setAlignment(Pos.CENTER_LEFT);
        button.setToggleGroup(group);
        button.setSelected(selected);
        button.getStyleClass().add("nav-button");
        return button;
    }

    private Node buildHeader() {
        screenTitle.getStyleClass().add("header-title");
        HBox header = new HBox(12, screenTitle);
        header.setAlignment(Pos.CENTER_LEFT);
        header.setPadding(new Insets(18, 24, 14, 24));
        header.getStyleClass().add("header");
        return header;
    }

    private Node buildControlsRow() {
        searchField.setPromptText("Search books…");
        searchField.getStyleClass().add("search-field");
        searchField.textProperty().addListener((observable, oldValue, newValue) -> renderBooks());
        HBox.setHgrow(searchField, Priority.ALWAYS);

        sortBox.setItems(FXCollections.observableArrayList(
                SORT_NEWEST, SORT_OLDEST, SORT_TITLE_ASC, SORT_TITLE_DESC));
        sortBox.setValue(SORT_NEWEST);
        sortBox.valueProperty().addListener((observable, oldValue, newValue) -> renderBooks());
        sortBox.getStyleClass().add("sort-box");

        Button refreshButton = new Button("Refresh");
        refreshButton.getStyleClass().add("refresh-button");
        refreshButton.setOnAction(event -> refreshBooks());

        Button importButton = new Button("Import PDF");
        importButton.getStyleClass().add("import-button");
        importButton.setOnAction(event -> importPdf(importButton));

        HBox controls = new HBox(10, searchField, sortBox, refreshButton, importButton);
        controls.setAlignment(Pos.CENTER_LEFT);
        return controls;
    }

    private Node buildCenter() {
        bookGrid.setHgap(18);
        bookGrid.setVgap(18);
        bookGrid.setPadding(new Insets(20));

        ScrollPane scrollPane = new ScrollPane(bookGrid);
        scrollPane.setFitToWidth(true);
        scrollPane.getStyleClass().add("book-scroll");
        // Keep cards wrapping with the window width.
        bookGrid.prefWidthProperty().bind(scrollPane.widthProperty().subtract(28));

        emptyLabel.getStyleClass().add("empty-label");
        emptyLabel.setAlignment(Pos.CENTER);

        loadingBox.setAlignment(Pos.CENTER);
        loadingBox.setPadding(new Insets(40));

        libraryContent = new VBox(loadingBox, emptyLabel, scrollPane);
        VBox.setVgrow(scrollPane, Priority.ALWAYS);

        placeholderTitle.getStyleClass().add("placeholder-title");
        placeholderMessage.getStyleClass().add("placeholder-message");
        placeholderMessage.setWrapText(true);
        VBox placeholderBox = new VBox(8, placeholderTitle, placeholderMessage);
        placeholderBox.setAlignment(Pos.CENTER);
        placeholderContent.getChildren().add(placeholderBox);

        StackPane center = new StackPane(libraryContent, placeholderContent, readerView);
        center.getStyleClass().add("center-area");
        // Library is shown first; placeholders swap in from the sidebar,
        // and the reader replaces everything while a book is open.
        placeholderContent.setVisible(false);
        placeholderContent.setManaged(false);
        readerView.setVisible(false);
        readerView.setManaged(false);
        return center;
    }

    private Node buildStatusBar() {
        selectedLabel.getStyleClass().add("selected-label");
        statusLabel.getStyleClass().add("status-label");
        openButton.getStyleClass().add("open-button");
        openButton.setDisable(true);
        openButton.setOnAction(event -> {
            if (selectedBook != null) {
                showReader(selectedBook);
            }
        });

        HBox bar = new HBox(12, selectedLabel, statusLabel, openButton);
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.setPadding(new Insets(10, 24, 12, 24));
        bar.getStyleClass().add("status-bar");
        HBox.setHgrow(selectedLabel, Priority.ALWAYS);
        return bar;
    }

    // ------------------------------------------------------------------
    // Sidebar sections
    // ------------------------------------------------------------------

    private void showSection(String section) {
        currentSection = section;
        screenTitle.setText(section.equals("Library") ? "My Library" : section);
        // Library, Continue Reading, Favorites and Recent all share the
        // book grid (filtered client-side over the loaded list); only
        // Settings is a placeholder.
        boolean showsBooks = section.equals("Library") || section.equals("Continue Reading")
                || section.equals("Favorites") || section.equals("Recent");
        controlsRow.setVisible(showsBooks);
        controlsRow.setManaged(showsBooks);

        if (showsBooks) {
            showCenterOnly(libraryContent);
            renderBooks();
        } else {
            placeholderTitle.setText(section);
            placeholderMessage.setText(switch (section) {
                case "Settings" -> "Appearance and reading settings arrive in Phase 3.";
                default -> "";
            });
            showCenterOnly(placeholderContent);
        }
    }

    /** Swaps the reader in for the current section (Open button). */
    private void showReader(BookInfo book) {
        readerIsOpen = true;
        showCenterOnly(readerView);
        readerView.openBook(book);
        Platform.runLater(() -> readerView.requestFocus());
        markBookOpened(book);
    }

    /**
     * Records the open on the backend (on a background thread) so the book
     * appears in Recent, ordered by most recently opened. The local copy is
     * updated from the backend response so returning to the library shows
     * the new ordering without a reload.
     */
    private void markBookOpened(BookInfo book) {
        if (book.id() == null) {
            return;
        }
        Task<BookInfo> task = new Task<>() {
            @Override
            protected BookInfo call() throws Exception {
                return apiClient.markBookOpened(book.id());
            }
        };
        task.setOnSucceeded(event -> replaceBook(task.getValue()));
        task.setOnFailed(event ->
                setStatus("Could not record recent open: " + rootMessage(task.getException())));
        new Thread(task, "bookflow-book-opened").start();
    }

    /** Reader's "Back to Library" target: close the book, show the library. */
    private void showLibrary() {
        readerIsOpen = false;
        showSection("Library");
    }

    /**
     * A progress save was confirmed by the backend: fold it into the
     * loaded list so cards / Continue Reading show fresh progress.
     * Unknown ids (e.g. a book deleted in the meantime) are ignored —
     * never resurrected. While the reader is open the (hidden) grid is
     * not re-rendered; returning to the library re-renders from this list.
     */
    private void onReadingProgressSaved(BookInfo updated) {
        if (updated == null || updated.id() == null) {
            return;
        }
        boolean found = false;
        for (int i = 0; i < allBooks.size(); i++) {
            if (updated.id().equals(allBooks.get(i).id())) {
                allBooks.set(i, updated);
                found = true;
                break;
            }
        }
        if (!found) {
            return;
        }
        if (selectedBook != null && updated.id().equals(selectedBook.id())) {
            selectedBook = updated;
        }
        if (!readerIsOpen) {
            renderBooks();
        }
    }

    /** Makes exactly one center child visible/managed. */
    private void showCenterOnly(Node toShow) {
        for (Node child : ((StackPane) root.getCenter()).getChildren()) {
            boolean show = child == toShow;
            child.setVisible(show);
            child.setManaged(show);
        }
    }

    // ------------------------------------------------------------------
    // Backend loading / importing (always on background Tasks)
    // ------------------------------------------------------------------

    /** Reloads the book list from the API. Safe to call any time. */
    public void refreshBooks() {
        Task<List<BookInfo>> task = new Task<>() {
            @Override
            protected List<BookInfo> call() throws Exception {
                return apiClient.fetchBooks();
            }
        };

        task.setOnRunning(event -> {
            loadingBox.setVisible(true);
            loadingBox.setManaged(true);
            setStatus("Loading books…");
        });
        task.setOnSucceeded(event -> {
            loadingBox.setVisible(false);
            loadingBox.setManaged(false);
            allBooks.clear();
            allBooks.addAll(task.getValue());
            backendStatusLabel.setText("● Backend connected");
            backendStatusLabel.getStyleClass().removeAll("backend-offline");
            backendStatusLabel.getStyleClass().add("backend-online");
            renderBooks();
            setStatus("Loaded " + allBooks.size() + " book(s) from the backend.");
        });
        task.setOnFailed(event -> {
            loadingBox.setVisible(false);
            loadingBox.setManaged(false);
            backendStatusLabel.setText("● Backend offline");
            backendStatusLabel.getStyleClass().removeAll("backend-online");
            backendStatusLabel.getStyleClass().add("backend-offline");
            setStatus("Could not load books: " + rootMessage(task.getException())
                    + " — is the BookFlow backend running on port 8765?");
        });

        new Thread(task, "bookflow-library-loader").start();
    }

    private void importPdf(Button importButton) {
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Import PDF");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("PDF files (*.pdf)", "*.pdf"));
        File chosen = chooser.showOpenDialog(importButton.getScene().getWindow());
        if (chosen == null) {
            return; // user cancelled
        }

        Task<BookInfo> task = new Task<>() {
            @Override
            protected BookInfo call() throws Exception {
                return apiClient.uploadPdf(chosen.toPath());
            }
        };

        task.setOnRunning(event -> {
            importButton.setDisable(true);
            setStatus("Importing " + chosen.getName() + "…");
        });
        task.setOnSucceeded(event -> {
            importButton.setDisable(false);
            setStatus("Imported \"" + task.getValue().title() + "\".");
            refreshBooks();
        });
        task.setOnFailed(event -> {
            importButton.setDisable(false);
            setStatus("Import failed: " + rootMessage(task.getException()));
        });

        new Thread(task, "bookflow-pdf-importer").start();
    }

    // ------------------------------------------------------------------
    // Delete (always on a background Task; the UI never freezes)
    // ------------------------------------------------------------------

    /**
     * Deletes one book after the user confirms. Shows a confirmation dialog
     * warning that the PDF file and cover thumbnail are permanently deleted
     * from local storage, then calls DELETE /api/books/{id} on a background
     * thread. The card stays in place unless the backend confirms success.
     */
    private void deleteBook(BookInfo book) {
        Long bookId = book.id();
        if (bookId == null || deletingBooks.contains(bookId)) {
            return; // ignore duplicate delete requests for the same book
        }

        Alert confirm = new Alert(Alert.AlertType.CONFIRMATION);
        confirm.setTitle("Delete book");
        confirm.setHeaderText("Delete \"" + safe(book.title()) + "\"?");
        confirm.setContentText("""
                This permanently removes the book from your library and deletes
                its PDF file and cover thumbnail from local storage. This cannot
                be undone.
                """);
        ButtonType deleteButton = new ButtonType("Delete", ButtonBar.ButtonData.OK_DONE);
        confirm.getButtonTypes().setAll(deleteButton, ButtonType.CANCEL);

        confirm.showAndWait().filter(response -> response == deleteButton).ifPresent(response -> startDelete(book));
    }

    /** Runs the actual DELETE call on a background thread and refreshes on success. */
    private void startDelete(BookInfo book) {
        Long bookId = book.id();
        deletingBooks.add(bookId);
        setDeleteInProgress(book, true);

        Task<Void> task = new Task<>() {
            @Override
            protected Void call() throws Exception {
                apiClient.deleteBook(bookId);
                return null;
            }
        };

        task.setOnSucceeded(event -> {
            deletingBooks.remove(bookId);
            setDeleteInProgress(book, false);
            coverCache.remove(bookId);
            coversUnavailable.remove(bookId);
            if (book.equals(selectedBook)) {
                selectedBook = null;
                selectedLabel.setText("No book selected");
                openButton.setDisable(true);
            }
            // A full reload makes the deleted book disappear from the
            // Library, Favorites and Recent views alike.
            refreshBooks();
            setStatus("Deleted \"" + safe(book.title()) + "\".");
        });

        task.setOnFailed(event -> {
            deletingBooks.remove(bookId);
            setDeleteInProgress(book, false);
            Throwable ex = task.getException();
            Alert error = new Alert(Alert.AlertType.ERROR);
            error.setTitle("Delete failed");
            error.setHeaderText("Could not delete \"" + safe(book.title()) + "\".");
            error.setContentText(rootMessage(ex));
            error.showAndWait();
            setStatus("Delete failed: " + rootMessage(ex));
        });

        new Thread(task, "bookflow-book-deleter").start();
    }

    private void setDeleteInProgress(BookInfo book, boolean inProgress) {
        for (BookCard card : visibleCards) {
            if (card.getBook().equals(book)) {
                card.setDeleteInProgress(inProgress);
            }
        }
    }

    // ------------------------------------------------------------------
    // Favorites (always on a background Task)
    // ------------------------------------------------------------------

    /**
     * Toggles a book's favorite state on the backend. The star only
     * changes once the backend confirms; unfavoriting a book while in the
     * Favorites view removes its card on re-render.
     */
    private void toggleFavorite(BookInfo book) {
        Long bookId = book.id();
        if (bookId == null || favoritingBooks.contains(bookId)) {
            return; // ignore duplicate toggle requests for the same book
        }
        favoritingBooks.add(bookId);
        setFavoriteInProgress(book, true);

        Task<BookInfo> task = new Task<>() {
            @Override
            protected BookInfo call() throws Exception {
                return apiClient.toggleFavorite(bookId);
            }
        };

        task.setOnSucceeded(event -> {
            favoritingBooks.remove(bookId);
            setFavoriteInProgress(book, false);
            BookInfo updated = task.getValue();
            replaceBook(updated);
            setStatus(updated.favorite()
                    ? "Added \"" + safe(book.title()) + "\" to favorites."
                    : "Removed \"" + safe(book.title()) + "\" from favorites.");
        });
        task.setOnFailed(event -> {
            favoritingBooks.remove(bookId);
            setFavoriteInProgress(book, false);
            renderBooks(); // restore the backend-confirmed state
            setStatus("Could not update favorite: " + rootMessage(task.getException()));
        });

        new Thread(task, "bookflow-book-favorite").start();
    }

    private void setFavoriteInProgress(BookInfo book, boolean inProgress) {
        for (BookCard card : visibleCards) {
            if (card.getBook().equals(book)) {
                card.setFavoriteInProgress(inProgress);
            }
        }
    }

    /** Replaces a book in the loaded list with its backend-confirmed copy and re-renders. */
    private void replaceBook(BookInfo updated) {
        for (int i = 0; i < allBooks.size(); i++) {
            if (updated.id() != null && updated.id().equals(allBooks.get(i).id())) {
                allBooks.set(i, updated);
                break;
            }
        }
        if (selectedBook != null && updated.id() != null && updated.id().equals(selectedBook.id())) {
            selectedBook = updated;
        }
        renderBooks();
    }

    // ------------------------------------------------------------------
    // Rendering (search + sort happen client-side over the loaded list)
    // ------------------------------------------------------------------

    private void renderBooks() {
        bookGrid.getChildren().clear();
        visibleCards.clear();

        String query = searchField.getText() == null ? "" : searchField.getText().trim().toLowerCase();

        // Section filter (Continue Reading / Favorites / Recent) over the
        // loaded list, then search. Continue Reading mirrors the backend:
        // saved progress only, completed books excluded.
        List<BookInfo> inSection = allBooks.stream()
                .filter(book -> switch (currentSection) {
                    case "Continue Reading" -> book.hasSavedProgress();
                    case "Favorites" -> book.favorite();
                    case "Recent" -> book.lastOpenedAt() != null;
                    default -> true;
                })
                .toList();

        List<BookInfo> filtered = inSection.stream()
                .filter(book -> query.isEmpty()
                        || safe(book.title()).toLowerCase().contains(query)
                        || safe(book.originalFileName()).toLowerCase().contains(query))
                // Recent and Continue Reading have fixed orderings whatever
                // the sort box says; other sections honor the sort box.
                .sorted(currentSection.equals("Recent")
                        ? Comparator.comparing(BookInfo::lastOpenedAt,
                                Comparator.nullsFirst(Comparator.reverseOrder()))
                        : currentSection.equals("Continue Reading")
                                ? Comparator.comparing(
                                        (BookInfo book) -> book.lastReadAt() != null
                                                ? book.lastReadAt() : book.lastOpenedAt(),
                                        Comparator.nullsFirst(Comparator.reverseOrder()))
                                : comparatorFor(sortBox.getValue()))
                .toList();

        for (BookInfo book : filtered) {
            BookCard card = new BookCard(book);
            card.setSelected(book.equals(selectedBook));
            card.setOnBookClicked(selected -> selectBook(selected));
            card.setOnDeleteRequested(this::deleteBook);
            card.setOnFavoriteToggled(this::toggleFavorite);
            if (favoritingBooks.contains(book.id())) {
                card.setFavoriteInProgress(true);
            }
            if (deletingBooks.contains(book.id())) {
                card.setDeleteInProgress(true);
            }
            loadCoverAsync(card);
            visibleCards.add(card);
            bookGrid.getChildren().add(card);
        }

        boolean empty = filtered.isEmpty();
        emptyLabel.setVisible(empty);
        emptyLabel.setManaged(empty);
        emptyLabel.setText(emptyMessage(inSection, query));
    }

    /** Empty-state text for the current section/search combination. */
    private String emptyMessage(List<BookInfo> inSection, String query) {
        if (!query.isEmpty()) {
            return "No books match your search.";
        }
        return switch (currentSection) {
            case "Continue Reading" -> allBooks.isEmpty()
                    ? "No books yet — import your first PDF to get started."
                    : "Nothing to continue yet — open a book and your place will be saved here.";
            case "Favorites" -> allBooks.isEmpty()
                    ? "No books yet — import a PDF and star it to see it here."
                    : "No favorites yet — click the star on a book to pin it here.";
            case "Recent" -> allBooks.isEmpty()
                    ? "No books yet — import your first PDF to get started."
                    : "No recent books yet — open a book and it will appear here.";
            default -> inSection.isEmpty()
                    ? "No books yet — import your first PDF to get started."
                    : "No books match your search.";
        };
    }

    private Comparator<BookInfo> comparatorFor(String sortChoice) {
        return switch (sortChoice == null ? SORT_NEWEST : sortChoice) {
            case SORT_OLDEST -> Comparator.comparing(BookInfo::createdAt,
                    Comparator.nullsLast(Comparator.naturalOrder()));
            case SORT_TITLE_ASC -> Comparator.comparing(book -> safe(book.title()).toLowerCase());
            case SORT_TITLE_DESC -> Comparator.comparing(
                    (BookInfo book) -> safe(book.title()).toLowerCase(), Comparator.reverseOrder());
            // "Newest first" is the backend's order; keep it by reversing
            // creation time. List.sort is stable, so equal timestamps keep
            // the backend order.
            default -> Comparator.comparing(BookInfo::createdAt,
                    Comparator.nullsFirst(Comparator.reverseOrder()));
        };
    }

    /**
     * Loads a book's cover thumbnail on a background thread and applies it
     * to the card. Cached per session; books without a cover (404) keep
     * their default initial-letter cover and are not refetched.
     */
    private void loadCoverAsync(BookCard card) {
        Long bookId = card.getBook().id();
        if (bookId == null) {
            return;
        }
        Image cached = coverCache.get(bookId);
        if (cached != null) {
            card.setCoverImage(cached);
            return;
        }
        if (coversUnavailable.contains(bookId)) {
            return;
        }

        Task<Image> task = new Task<>() {
            @Override
            protected Image call() throws Exception {
                byte[] pngBytes = apiClient.getCoverBytes(bookId);
                return pngBytes == null ? null : new Image(new ByteArrayInputStream(pngBytes));
            }
        };

        task.setOnSucceeded(event -> {
            Image image = task.getValue();
            if (image != null) {
                coverCache.put(bookId, image);
                card.setCoverImage(image);
            } else {
                coversUnavailable.add(bookId);
            }
        });
        task.setOnFailed(event -> {
            // Transient failure: keep the default cover and retry on next render.
        });

        new Thread(task, "bookflow-cover-loader").start();
    }

    private void selectBook(BookInfo book) {
        selectedBook = book;
        for (BookCard card : visibleCards) {
            card.setSelected(card.getBook().equals(book));
        }
        selectedLabel.setText("Selected: " + book.title() + " (" + book.pageCount() + " pages)");
        openButton.setDisable(false);
    }

    // ------------------------------------------------------------------
    // Small helpers
    // ------------------------------------------------------------------

    private void setStatus(String message) {
        // Task callbacks already run on the FX thread; Platform.runLater
        // keeps this safe if called from anywhere else in the future.
        Platform.runLater(() -> statusLabel.setText(message));
    }

    private String safe(String value) {
        return value == null ? "" : value;
    }

    private String rootMessage(Throwable throwable) {
        Throwable current = throwable;
        while (current.getCause() != null) {
            current = current.getCause();
        }
        return current.getMessage() == null ? current.getClass().getSimpleName() : current.getMessage();
    }
}
