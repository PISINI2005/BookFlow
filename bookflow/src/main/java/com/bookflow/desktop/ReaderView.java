package com.bookflow.desktop;

import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.rendering.PDFRenderer;

import javafx.application.Platform;
import javafx.concurrent.Task;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressIndicator;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.image.PixelFormat;
import javafx.scene.image.PixelWriter;
import javafx.scene.image.WritableImage;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.effect.DropShadow;
import javafx.scene.paint.Color;

/**
 * In-window PDF reader: downloads the PDF through the backend API,
 * renders pages on demand with PDFBox, and displays them in JavaFX.
 *
 * <p>All downloading/parsing/rendering runs on background threads (a
 * single-thread executor serializes PDFBox work, since a PDDocument is
 * not thread-safe). The JavaFX Application Thread only ever displays
 * finished images.</p>
 */
public class ReaderView extends BorderPane {

    private static final double BASE_DPI = 180.0;
    private static final double MIN_DPI = 100.0;
    private static final double MAX_DPI = 360.0;
    private static final double ZOOM_STEP = 1.25;
    private static final double MIN_ZOOM = 0.5;
    private static final double MAX_ZOOM = 3.0;
    private static final int MAX_CACHE_ENTRIES = 10;

    private final BookApiClient apiClient;
    private final Runnable onBackToLibrary;
    private final ExecutorService renderExecutor;

    // Toolbar
    private final Label titleLabel = new Label();
    private final TextField pageField = new TextField();
    private final Label totalPagesLabel = new Label("/ –");
    private final Button previousButton = new Button("‹ Prev");
    private final Button nextButton = new Button("Next ›");
    private final Button zoomOutButton = new Button("−");
    private final Button zoomInButton = new Button("+");
    private final Label zoomLabel = new Label("100%");
    private final ToggleButton twoPageToggle = new ToggleButton("Two pages");
    private final ProgressIndicator busyIndicator = new ProgressIndicator();

    // Page area
    private final HBox pagesBox = new HBox(16);
    private final ScrollPane scrollPane = new ScrollPane(pagesBox);
    private final Label centerMessage = new Label();
    private final Label statusLabel = new Label();

    // PDF state (document/renderer are only touched on the render executor
    // or inside JavaFX callbacks, never concurrently)
    private BookInfo book;
    private PDDocument document;
    private PDFRenderer renderer;
    private int totalPages;
    private int currentPage;
    private double zoomFactor = 1.0;
    private boolean twoPageMode;
    private int lastRenderedDpi = -1;
    private Task<?> currentTask;
    private int renderSequence;
    private int loadSequence;

    private final List<ImageView> pageViews = new ArrayList<>();
    private final Map<String, Image> imageCache = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Image> eldest) {
            return size() > MAX_CACHE_ENTRIES;
        }
    };

    public ReaderView(BookApiClient apiClient, Runnable onBackToLibrary) {
        this.apiClient = apiClient;
        this.onBackToLibrary = onBackToLibrary;
        this.renderExecutor = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "bookflow-pdf-render");
            thread.setDaemon(true);
            return thread;
        });

        setTop(buildToolbar());
        setCenter(buildPageArea());
        setBottom(buildStatusBar());

        setFocusTraversable(true);
        setOnKeyPressed(this::handleKeyPressed);
        scrollPane.setOnMouseClicked(event -> requestFocus());
    }

    // ------------------------------------------------------------------
    // Public API used by LibraryView
    // ------------------------------------------------------------------

    /** Opens a book: downloads it via the API and renders its first page(s). */
    public void openBook(BookInfo bookToOpen) {
        this.book = bookToOpen;
        this.currentPage = 0;
        this.zoomFactor = 1.0;
        this.totalPages = 0;
        this.lastRenderedDpi = -1;

        titleLabel.setText(bookToOpen.title());
        pageField.setText("–");
        totalPagesLabel.setText("/ –");
        updateZoomLabel();
        clearPages();
        setCenterMessage("Loading \"" + bookToOpen.title() + "\"…");
        setStatus("Downloading from BookFlow backend…");
        updateNavButtons();

        int sequence = ++loadSequence;
        Task<LoadedPdf> loadTask = new Task<>() {
            @Override
            protected LoadedPdf call() throws Exception {
                // Runs on the single render thread: closing any previous
                // document here guarantees no render is using it.
                closeDocumentInternal();
                byte[] pdfBytes = apiClient.downloadPdfBytes(bookToOpen.id());
                PDDocument loaded = Loader.loadPDF(pdfBytes);
                return new LoadedPdf(loaded, loaded.getNumberOfPages());
            }
        };

        loadTask.setOnRunning(event -> busyIndicator.setVisible(true));
        loadTask.setOnSucceeded(event -> {
            busyIndicator.setVisible(false);
            if (sequence != loadSequence) {
                // Superseded by a newer openBook() call; discard this one.
                closeQuietly(loadTask.getValue().document());
                return;
            }
            LoadedPdf loaded = loadTask.getValue();
            document = loaded.document();
            renderer = new PDFRenderer(document);
            totalPages = loaded.pageCount();
            totalPagesLabel.setText("/ " + totalPages);
            setCenterMessage(null);
            setStatus("Loaded " + totalPages + " page(s).");
            showPage(0);
        });
        loadTask.setOnFailed(event -> {
            busyIndicator.setVisible(false);
            if (sequence != loadSequence) {
                return;
            }
            String detail = rootMessage(loadTask.getException());
            setCenterMessage("Could not open this PDF.\nThe file may be corrupt or missing on the server.");
            setStatus("Open failed: " + detail);
            updateNavButtons();
        });

        currentTask = loadTask;
        renderExecutor.submit(loadTask);
    }

    /** Closes the current PDF document. Called when returning to the library. */
    public void closeCurrentBook() {
        loadSequence++;
        renderSequence++;
        if (currentTask != null) {
            currentTask.cancel();
        }
        renderExecutor.execute(this::closeDocumentInternal);
        document = null;
        renderer = null;
        totalPages = 0;
        currentPage = 0;
        clearPages();
        setCenterMessage(null);
        titleLabel.setText("");
        pageField.setText("–");
        totalPagesLabel.setText("/ –");
        updateNavButtons();
    }

    // ------------------------------------------------------------------
    // Layout
    // ------------------------------------------------------------------

    private HBox buildToolbar() {
        Button backButton = new Button("← Back to Library");
        backButton.getStyleClass().add("reader-back");
        backButton.setOnAction(event -> {
            closeCurrentBook();
            onBackToLibrary.run();
        });

        titleLabel.getStyleClass().add("reader-title");
        titleLabel.setMinWidth(0);

        previousButton.getStyleClass().add("reader-button");
        previousButton.setOnAction(event -> showPage(currentPage - step()));

        pageField.getStyleClass().add("page-field");
        pageField.setPrefWidth(52);
        pageField.setAlignment(Pos.CENTER);
        pageField.setOnAction(event -> goToEnteredPage());
        pageField.focusedProperty().addListener((observable, oldValue, focused) -> {
            if (!focused) {
                updatePageField();
            }
        });

        totalPagesLabel.getStyleClass().add("page-total");

        nextButton.getStyleClass().add("reader-button");
        nextButton.setOnAction(event -> showPage(currentPage + step()));

        zoomOutButton.getStyleClass().add("reader-button");
        zoomOutButton.setOnAction(event -> changeZoom(1 / ZOOM_STEP));

        zoomLabel.getStyleClass().add("zoom-label");
        zoomLabel.setMinWidth(44);
        zoomLabel.setAlignment(Pos.CENTER);

        zoomInButton.getStyleClass().add("reader-button");
        zoomInButton.setOnAction(event -> changeZoom(ZOOM_STEP));

        Button fitButton = new Button("Fit to Width");
        fitButton.getStyleClass().add("reader-button");
        fitButton.setOnAction(event -> fitToWidth());

        twoPageToggle.getStyleClass().add("reader-toggle");
        twoPageToggle.setOnAction(event -> {
            twoPageMode = twoPageToggle.isSelected();
            if (document != null) {
                showPage(currentPage);
            }
        });

        busyIndicator.setPrefSize(20, 20);
        busyIndicator.setVisible(false);

        HBox toolbar = new HBox(10, backButton, titleLabel, previousButton, pageField,
                totalPagesLabel, nextButton, zoomOutButton, zoomLabel, zoomInButton,
                fitButton, twoPageToggle, busyIndicator);
        toolbar.setAlignment(Pos.CENTER_LEFT);
        toolbar.setPadding(new Insets(12, 20, 12, 20));
        toolbar.getStyleClass().add("reader-toolbar");
        HBox.setHgrow(titleLabel, Priority.ALWAYS);
        return toolbar;
    }

    private StackPane buildPageArea() {
        pagesBox.setAlignment(Pos.TOP_CENTER);
        pagesBox.setPadding(new Insets(24, 16, 24, 16));

        scrollPane.setFitToWidth(true);
        scrollPane.getStyleClass().add("reader-scroll");
        scrollPane.viewportBoundsProperty().addListener((observable, oldBounds, newBounds) -> updateFitWidths());

        centerMessage.getStyleClass().add("reader-message");
        centerMessage.setWrapText(true);
        centerMessage.setAlignment(Pos.CENTER);
        centerMessage.setMaxWidth(520);

        StackPane area = new StackPane(scrollPane, centerMessage);
        area.getStyleClass().add("reader-area");
        return area;
    }

    private HBox buildStatusBar() {
        statusLabel.getStyleClass().add("status-label");
        HBox bar = new HBox(statusLabel);
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.setPadding(new Insets(8, 20, 10, 20));
        bar.getStyleClass().add("status-bar");
        return bar;
    }

    // ------------------------------------------------------------------
    // Navigation & rendering
    // ------------------------------------------------------------------

    private int step() {
        return twoPageMode ? 2 : 1;
    }

    private void goToEnteredPage() {
        if (totalPages <= 0) {
            return;
        }
        try {
            int entered = Integer.parseInt(pageField.getText().trim());
            showPage(entered - 1);
        } catch (NumberFormatException ex) {
            updatePageField();
            setStatus("Please enter a page number between 1 and " + totalPages + ".");
        }
    }

    private void showPage(int startPage) {
        if (document == null || totalPages <= 0) {
            return;
        }
        int start = Math.max(0, Math.min(startPage, totalPages - 1));
        if (twoPageMode) {
            start -= start % 2;
        }
        currentPage = start;

        int dpi = effectiveDpi();
        if (dpi != lastRenderedDpi) {
            imageCache.clear();
            lastRenderedDpi = dpi;
        }

        int sequence = ++renderSequence;
        List<Integer> visiblePages = visiblePageIndexes(start);
        Task<Map<Integer, Image>> renderTask = new Task<>() {
            @Override
            protected Map<Integer, Image> call() throws Exception {
                Map<Integer, Image> rendered = new LinkedHashMap<>();
                for (int pageIndex : visiblePages) {
                    String key = pageIndex + "@" + dpi;
                    Image cached = imageCache.get(key);
                    if (cached != null) {
                        rendered.put(pageIndex, cached);
                        continue;
                    }
                    BufferedImage buffered = renderer.renderImageWithDPI(pageIndex, dpi);
                    Image image = toFxImage(buffered);
                    imageCache.put(key, image);
                    rendered.put(pageIndex, image);
                }
                return rendered;
            }
        };

        renderTask.setOnRunning(event -> busyIndicator.setVisible(true));
        renderTask.setOnSucceeded(event -> {
            busyIndicator.setVisible(false);
            if (sequence == renderSequence) {
                displayPages(renderTask.getValue());
            }
        });
        renderTask.setOnFailed(event -> {
            busyIndicator.setVisible(false);
            if (sequence == renderSequence) {
                setStatus("Could not render page: " + rootMessage(renderTask.getException()));
            }
        });

        if (currentTask != null) {
            currentTask.cancel();
        }
        currentTask = renderTask;
        renderExecutor.submit(renderTask);
        updatePageField();
        updateNavButtons();
    }

    private List<Integer> visiblePageIndexes(int start) {
        List<Integer> indexes = new ArrayList<>();
        indexes.add(start);
        if (twoPageMode && start + 1 < totalPages) {
            indexes.add(start + 1);
        }
        return indexes;
    }

    private void displayPages(Map<Integer, Image> images) {
        clearPages();
        setCenterMessage(null);

        for (Map.Entry<Integer, Image> entry : images.entrySet()) {
            ImageView imageView = new ImageView(entry.getValue());
            imageView.setPreserveRatio(true);
            imageView.setSmooth(true);
            imageView.setEffect(new DropShadow(18, 0, 4, Color.rgb(0, 0, 0, 0.55)));
            imageView.getStyleClass().add("reader-page");
            pageViews.add(imageView);
            pagesBox.getChildren().add(imageView);
        }
        updateFitWidths();
        updatePageField();
        updateNavButtons();
        setStatus("Page " + (currentPage + 1) + " of " + totalPages
                + (twoPageMode && currentPage + 1 < totalPages ? "–" + (currentPage + 2) : ""));
    }

    // ------------------------------------------------------------------
    // Zoom & fit
    // ------------------------------------------------------------------

    private void changeZoom(double multiplier) {
        double newZoom = Math.max(MIN_ZOOM, Math.min(MAX_ZOOM, zoomFactor * multiplier));
        if (newZoom == zoomFactor) {
            return;
        }
        zoomFactor = newZoom;
        updateZoomLabel();
        if (document != null) {
            showPage(currentPage);
        }
    }

    private void fitToWidth() {
        if (zoomFactor != 1.0) {
            zoomFactor = 1.0;
            updateZoomLabel();
            if (document != null) {
                showPage(currentPage);
                return;
            }
        }
        updateFitWidths();
    }

    private int effectiveDpi() {
        double dpi = Math.max(MIN_DPI, Math.min(MAX_DPI, BASE_DPI * zoomFactor));
        return (int) Math.round(dpi);
    }

    private void updateFitWidths() {
        double viewportWidth = scrollPane.getViewportBounds() == null
                ? 0 : scrollPane.getViewportBounds().getWidth();
        if (viewportWidth <= 0) {
            viewportWidth = scrollPane.getWidth() > 0 ? scrollPane.getWidth() : 1024;
        }
        double perPageWidth = (twoPageMode
                ? (viewportWidth - 72) / 2.0
                : viewportWidth - 40) * zoomFactor;
        perPageWidth = Math.max(200, perPageWidth);
        for (ImageView view : pageViews) {
            view.setFitWidth(perPageWidth);
        }
    }

    // ------------------------------------------------------------------
    // Keyboard shortcuts
    // ------------------------------------------------------------------

    private void handleKeyPressed(KeyEvent event) {
        if (event.isControlDown()
                && (event.getCode() == KeyCode.EQUALS || event.getCode() == KeyCode.ADD)) {
            changeZoom(ZOOM_STEP);
            event.consume();
        } else if (event.isControlDown()
                && (event.getCode() == KeyCode.MINUS || event.getCode() == KeyCode.SUBTRACT)) {
            changeZoom(1 / ZOOM_STEP);
            event.consume();
        } else if (event.getCode() == KeyCode.LEFT) {
            showPage(currentPage - step());
            event.consume();
        } else if (event.getCode() == KeyCode.RIGHT) {
            showPage(currentPage + step());
            event.consume();
        }
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    /** Converts a PDFBox-rendered BufferedImage to a JavaFX Image (no extra deps). */
    private Image toFxImage(BufferedImage bufferedImage) {
        BufferedImage argbImage = bufferedImage;
        if (bufferedImage.getType() != BufferedImage.TYPE_INT_ARGB) {
            argbImage = new BufferedImage(bufferedImage.getWidth(), bufferedImage.getHeight(),
                    BufferedImage.TYPE_INT_ARGB);
            Graphics2D graphics = argbImage.createGraphics();
            graphics.drawImage(bufferedImage, 0, 0, null);
            graphics.dispose();
        }
        int[] pixels = ((DataBufferInt) argbImage.getRaster().getDataBuffer()).getData();
        WritableImage fxImage = new WritableImage(argbImage.getWidth(), argbImage.getHeight());
        fxImage.getPixelWriter().setPixels(0, 0, argbImage.getWidth(), argbImage.getHeight(),
                PixelFormat.getIntArgbInstance(), pixels, 0, argbImage.getWidth());
        return fxImage;
    }

    private record LoadedPdf(PDDocument document, int pageCount) {
    }

    /** Must only run on the render executor thread. */
    private void closeDocumentInternal() {
        if (document != null) {
            closeQuietly(document);
            document = null;
            renderer = null;
        }
    }

    private void closeQuietly(PDDocument doc) {
        try {
            doc.close();
        } catch (IOException ex) {
            System.err.println("Could not close PDF document: " + ex.getMessage());
        }
    }

    private void clearPages() {
        pagesBox.getChildren().clear();
        pageViews.clear();
    }

    private void setCenterMessage(String message) {
        centerMessage.setText(message == null ? "" : message);
        boolean show = message != null && !message.isBlank();
        centerMessage.setVisible(show);
        centerMessage.setManaged(show);
    }

    private void setStatus(String message) {
        Platform.runLater(() -> statusLabel.setText(message));
    }

    private void updatePageField() {
        pageField.setText(totalPages > 0 ? String.valueOf(currentPage + 1) : "–");
    }

    private void updateZoomLabel() {
        zoomLabel.setText(Math.round(zoomFactor * 100) + "%");
    }

    private void updateNavButtons() {
        boolean hasDocument = document != null && totalPages > 0;
        previousButton.setDisable(!hasDocument || currentPage <= 0);
        nextButton.setDisable(!hasDocument || currentPage + step() >= totalPages);
        pageField.setDisable(!hasDocument);
    }

    private String rootMessage(Throwable throwable) {
        Throwable current = throwable;
        while (current.getCause() != null) {
            current = current.getCause();
        }
        return current.getMessage() == null ? current.getClass().getSimpleName() : current.getMessage();
    }
}
