package com.bookflow.desktop;

import java.io.File;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.concurrent.Task;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressIndicator;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;

/**
 * Main BookFlow window content: sidebar (Library / Favorites / Recent /
 * Settings), header (title, search, sort, import), the book grid, and a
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

    private final List<BookInfo> allBooks = new ArrayList<>();
    private final List<BookCard> visibleCards = new ArrayList<>();
    private BookInfo selectedBook;
    private ReaderView readerView;
    private VBox libraryContent;

    public LibraryView(BookApiClient apiClient) {
        this.apiClient = apiClient;
        this.readerView = new ReaderView(apiClient, this::showLibrary);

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
        ToggleButton favoritesBtn = navButton("Favorites", false, navGroup);
        ToggleButton recentBtn = navButton("Recent", false, navGroup);
        ToggleButton settingsBtn = navButton("Settings", false, navGroup);

        navGroup.selectedToggleProperty().addListener((observable, oldToggle, newToggle) -> {
            if (newToggle instanceof ToggleButton button) {
                showSection(button.getText());
            }
        });

        backendStatusLabel.getStyleClass().add("backend-status");

        VBox sidebar = new VBox(10, appTitle, appSubtitle, libraryBtn, favoritesBtn, recentBtn, settingsBtn);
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
        screenTitle.setText(section.equals("Library") ? "My Library" : section);
        boolean isLibrary = section.equals("Library");
        controlsRow.setVisible(isLibrary);
        controlsRow.setManaged(isLibrary);

        if (isLibrary) {
            showCenterOnly(libraryContent);
        } else {
            placeholderTitle.setText(section);
            placeholderMessage.setText(switch (section) {
                case "Favorites" -> "Star books to pin them here. Favorites arrive in Phase 4.";
                case "Recent" -> "Books you have read recently will appear here in Phase 4.";
                case "Settings" -> "Appearance and reading settings arrive in Phase 3.";
                default -> "";
            });
            showCenterOnly(placeholderContent);
        }
    }

    /** Swaps the reader in for the current section (Open button). */
    private void showReader(BookInfo book) {
        showCenterOnly(readerView);
        readerView.openBook(book);
        Platform.runLater(() -> readerView.requestFocus());
    }

    /** Reader's "Back to Library" target: close the book, show the library. */
    private void showLibrary() {
        showSection("Library");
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
    // Rendering (search + sort happen client-side over the loaded list)
    // ------------------------------------------------------------------

    private void renderBooks() {
        bookGrid.getChildren().clear();
        visibleCards.clear();

        String query = searchField.getText() == null ? "" : searchField.getText().trim().toLowerCase();
        List<BookInfo> filtered = allBooks.stream()
                .filter(book -> query.isEmpty()
                        || safe(book.title()).toLowerCase().contains(query)
                        || safe(book.originalFileName()).toLowerCase().contains(query))
                .sorted(comparatorFor(sortBox.getValue()))
                .toList();

        for (BookInfo book : filtered) {
            BookCard card = new BookCard(book);
            card.setSelected(book.equals(selectedBook));
            card.setOnBookClicked(selected -> selectBook(selected));
            visibleCards.add(card);
            bookGrid.getChildren().add(card);
        }

        boolean empty = filtered.isEmpty();
        emptyLabel.setVisible(empty);
        emptyLabel.setManaged(empty);
        emptyLabel.setText(allBooks.isEmpty()
                ? "No books yet — import your first PDF to get started."
                : "No books match your search.");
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
