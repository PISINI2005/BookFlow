package com.bookflow.desktop;

import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.IOException;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.rendering.PDFRenderer;

import javafx.animation.AnimationTimer;
import javafx.application.Platform;
import javafx.concurrent.Task;
import javafx.geometry.Bounds;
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
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.paint.Color;
import javafx.scene.paint.CycleMethod;
import javafx.scene.paint.LinearGradient;
import javafx.scene.paint.Stop;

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
    /** Serializes progress saves so rapid page turns cannot land out of order. */
    private final ExecutorService progressExecutor;
    /** Notified (on the FX thread) with the backend-confirmed book after each saved progress update. */
    private Consumer<BookInfo> onProgressUpdated;
    /** Last (bookId, page) handed to the progress saver — avoids saving the same page twice (zoom re-renders). */
    private Long lastSavedProgressBookId;
    private int lastSavedProgressPage = -1;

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
    private final ToggleButton bookmarkToggle = new ToggleButton("Bookmark");
    private final ProgressIndicator busyIndicator = new ProgressIndicator();

    // Bookmarks panel
    private final VBox bookmarkRowsBox = new VBox(6);
    private final Label bookmarksEmptyLabel = new Label(
            "No bookmarks yet.\nUse the Bookmark button to save this page.");
    private final List<BookmarkInfo> bookmarks = new ArrayList<>();

    // Page area
    private final HBox pagesBox = new HBox(16);
    private final ScrollPane scrollPane = new ScrollPane();
    /** Overlay the page-curl animation is drawn on (same size/origin as pagesBox). */
    private final Canvas curlCanvas = new Canvas();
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

    // Page-curl animation state
    private AnimationTimer curlTimer;
    private long curlStartNanos;
    private PendingCurl activeCurl;
    private boolean curlAnimating;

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
        this.progressExecutor = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "bookflow-progress-saver");
            thread.setDaemon(true);
            return thread;
        });

        setTop(buildToolbar());

        StackPane pageArea = buildPageArea();
        HBox centerRow = new HBox(pageArea, buildBookmarksPanel());
        HBox.setHgrow(pageArea, Priority.ALWAYS);
        setCenter(centerRow);

        setBottom(buildStatusBar());

        setFocusTraversable(true);
        setOnKeyPressed(this::handleKeyPressed);
        scrollPane.setOnMouseClicked(event -> requestFocus());
    }

    // ------------------------------------------------------------------
    // Public API used by LibraryView
    // ------------------------------------------------------------------

    /** Registers who learns about backend-confirmed progress updates (the library list). */
    public void setOnProgressUpdated(Consumer<BookInfo> handler) {
        this.onProgressUpdated = handler;
    }

    /** Opens a book: downloads it via the API and renders its saved page (or the first page). */
    public void openBook(BookInfo bookToOpen) {
        // Persist the outgoing book's current page before switching books.
        if (this.book != null && document != null && totalPages > 0) {
            saveReadingProgressAsync(currentPage + 1);
        }
        finishCurlAnimation();
        this.book = bookToOpen;
        lastSavedProgressBookId = null;
        lastSavedProgressPage = -1;
        this.currentPage = 0;
        this.zoomFactor = 1.0;
        this.totalPages = 0;
        this.lastRenderedDpi = -1;

        titleLabel.setText(bookToOpen.title());
        pageField.setText("–");
        totalPagesLabel.setText("/ –");
        updateZoomLabel();
        clearPages();
        bookmarks.clear();
        renderBookmarkRows();
        bookmarkToggle.setSelected(false);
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
            // Restore the saved page (clamped to this document), else page 1.
            int restoreIndex = bookToOpen.restorePageIndex(totalPages);
            setStatus("Loaded " + totalPages + " page(s)."
                    + (restoreIndex > 0 ? " Picked up on page " + (restoreIndex + 1) + "." : ""));
            showPage(restoreIndex);
            fetchBookmarks();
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
        // Final progress save on exit (async; skipped if this page was
        // already saved when it was displayed). Runs before state clears.
        if (book != null && document != null && totalPages > 0) {
            saveReadingProgressAsync(currentPage + 1);
        }
        finishCurlAnimation();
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
        bookmarks.clear();
        renderBookmarkRows();
        bookmarkToggle.setSelected(false);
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

        bookmarkToggle.getStyleClass().add("reader-toggle");
        bookmarkToggle.setOnAction(event -> toggleBookmarkForCurrentPage());

        busyIndicator.setPrefSize(20, 20);
        busyIndicator.setVisible(false);

        HBox toolbar = new HBox(10, backButton, titleLabel, previousButton, pageField,
                totalPagesLabel, nextButton, zoomOutButton, zoomLabel, zoomInButton,
                fitButton, twoPageToggle, bookmarkToggle, busyIndicator);
        toolbar.setAlignment(Pos.CENTER_LEFT);
        toolbar.setPadding(new Insets(12, 20, 12, 20));
        toolbar.getStyleClass().add("reader-toolbar");
        HBox.setHgrow(titleLabel, Priority.ALWAYS);
        return toolbar;
    }

    private StackPane buildPageArea() {
        pagesBox.setAlignment(Pos.TOP_CENTER);
        pagesBox.setPadding(new Insets(24, 16, 24, 16));

        // The destination pages live in pagesBox; the curling page is drawn
        // on curlCanvas directly on top of them (same origin and size).
        StackPane contentStack = new StackPane(pagesBox, curlCanvas);
        contentStack.setAlignment(Pos.TOP_LEFT);
        curlCanvas.widthProperty().bind(pagesBox.widthProperty());
        curlCanvas.heightProperty().bind(pagesBox.heightProperty());
        scrollPane.setContent(contentStack);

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

    private VBox buildBookmarksPanel() {
        Label heading = new Label("Bookmarks");
        heading.getStyleClass().add("reader-panel-title");

        bookmarksEmptyLabel.getStyleClass().add("book-meta");
        bookmarksEmptyLabel.setWrapText(true);

        bookmarkRowsBox.setPadding(new Insets(4, 2, 4, 2));

        ScrollPane rowsScroll = new ScrollPane(bookmarkRowsBox);
        rowsScroll.setFitToWidth(true);
        rowsScroll.getStyleClass().add("reader-scroll");
        VBox.setVgrow(rowsScroll, Priority.ALWAYS);

        VBox panel = new VBox(10, heading, rowsScroll, bookmarksEmptyLabel);
        panel.setPrefWidth(232);
        panel.setPadding(new Insets(14, 12, 14, 12));
        panel.getStyleClass().add("reader-bookmarks-panel");
        return panel;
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
        // Rapid navigation: snap any running curl to its finished state
        // (the destination page is already displayed underneath) so
        // animations can never overlap.
        if (curlAnimating) {
            finishCurlAnimation();
        }
        int start = Math.max(0, Math.min(startPage, totalPages - 1));
        if (twoPageMode) {
            start -= start % 2;
        }
        int previousPage = currentPage;
        CurlDirection direction = start > currentPage ? CurlDirection.NEXT
                : start < currentPage ? CurlDirection.PREV : null;
        PendingCurl pendingCurl = direction == null ? null : captureTurningPage(direction);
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
                if (pendingCurl != null) {
                    startCurlAnimation(pendingCurl);
                }
            }
        });
        renderTask.setOnFailed(event -> {
            busyIndicator.setVisible(false);
            if (sequence == renderSequence) {
                currentPage = previousPage;
                updatePageField();
                updateNavButtons();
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
        updateBookmarkToggle();
        renderBookmarkRows();
        // Persist where the reader landed (also covers the restored page
        // on open). Async + de-duplicated, so zoom re-renders don't spam.
        saveReadingProgressAsync(currentPage + 1);
        setStatus("Page " + (currentPage + 1) + " of " + totalPages
                + (twoPageMode && currentPage + 1 < totalPages ? "–" + (currentPage + 2) : ""));
    }

    // ------------------------------------------------------------------
    // Page-curl animation
    //
    // The destination page(s) are displayed normally in pagesBox. On top
    // of them, an AnimationTimer redraws the *previous* page onto
    // curlCanvas every frame: the page is sliced into thin vertical
    // strips, and each strip is repositioned by a cylindrical curl model
    // (flat page -> wraps around a cylinder at the crease -> folded back
    // over the flat region showing its shaded back side). A soft shadow
    // gradient on the destination page sells the lift-off-the-page feel.
    // ------------------------------------------------------------------

    private enum CurlDirection { NEXT, PREV }

    private record PageRect(double x, double y, double width, double height) {
    }

    private record PendingCurl(Image image, PageRect rect, CurlDirection direction) {
    }

    private static final double CURL_DURATION_MS = 550;

    /** Snapshots the page that is about to turn (image + on-screen rect) before it is replaced. */
    private PendingCurl captureTurningPage(CurlDirection direction) {
        if (pageViews.isEmpty()) {
            return null;
        }
        // Forward in two-page mode turns the right page; everything else
        // turns the first visible page (the only page, or the left one
        // when going backward in two-page mode).
        ImageView turningView = direction == CurlDirection.NEXT && twoPageMode && pageViews.size() > 1
                ? pageViews.get(1)
                : pageViews.get(0);
        if (turningView.getImage() == null) {
            return null;
        }
        Bounds bounds = turningView.getBoundsInParent();
        PageRect rect = new PageRect(bounds.getMinX(), bounds.getMinY(), bounds.getWidth(), bounds.getHeight());
        return new PendingCurl(turningView.getImage(), rect, direction);
    }

    private void startCurlAnimation(PendingCurl pending) {
        if (pending == null || pending.image() == null || pending.rect().width() <= 0) {
            return;
        }
        activeCurl = pending;
        curlAnimating = true;
        drawCurlFrame(pending, 0);

        if (curlTimer == null) {
            curlTimer = new AnimationTimer() {
                @Override
                public void handle(long now) {
                    if (activeCurl == null) {
                        stop();
                        return;
                    }
                    double progress = (now - curlStartNanos) / 1_000_000.0 / CURL_DURATION_MS;
                    if (progress >= 1.0) {
                        drawCurlFrame(activeCurl, 1.0);
                        finishCurlAnimation();
                    } else {
                        drawCurlFrame(activeCurl, progress);
                    }
                }
            };
        }
        curlStartNanos = System.nanoTime();
        curlTimer.start();
    }

    /** Stops the animation and clears the overlay, leaving the destination page fully visible. */
    private void finishCurlAnimation() {
        if (curlTimer != null) {
            curlTimer.stop();
        }
        curlAnimating = false;
        activeCurl = null;
        GraphicsContext gc = curlCanvas.getGraphicsContext2D();
        gc.clearRect(0, 0, curlCanvas.getWidth(), curlCanvas.getHeight());
    }

    private void drawCurlFrame(PendingCurl curl, double rawProgress) {
        PageRect rect = curl.rect();
        Image source = curl.image();
        GraphicsContext gc = curlCanvas.getGraphicsContext2D();
        gc.clearRect(0, 0, curlCanvas.getWidth(), curlCanvas.getHeight());
        if (source == null || rect.width() <= 0 || rect.height() <= 0) {
            return;
        }

        boolean forward = curl.direction() == CurlDirection.NEXT;
        double progress = easeInOutCubic(Math.max(0, Math.min(1, rawProgress)));
        double creasePageX = forward
                ? rect.x() + rect.width() * (1 - progress)
                : rect.x() + rect.width() * progress;
        double radius = Math.max(10, rect.width() * 0.16
                * Math.sin(Math.PI * Math.min(1.0, progress * 1.08)));

        // Soft shadow cast by the lifting page onto the revealed destination.
        double shadowWidth = rect.width() * 0.30;
        LinearGradient shadow;
        if (forward) {
            shadow = new LinearGradient(creasePageX, 0, creasePageX + shadowWidth, 0, false,
                    CycleMethod.NO_CYCLE,
                    new Stop(0, Color.rgb(0, 0, 0, 0.38)),
                    new Stop(1, Color.rgb(0, 0, 0, 0)));
            gc.setFill(shadow);
            gc.fillRect(creasePageX, rect.y(), shadowWidth, rect.height());
        } else {
            shadow = new LinearGradient(creasePageX - shadowWidth, 0, creasePageX, 0, false,
                    CycleMethod.NO_CYCLE,
                    new Stop(0, Color.rgb(0, 0, 0, 0)),
                    new Stop(1, Color.rgb(0, 0, 0, 0.38)));
            gc.setFill(shadow);
            gc.fillRect(creasePageX - shadowWidth, rect.y(), shadowWidth, rect.height());
        }

        // Draw the turning page strip by strip through the curl model.
        double sourceWidth = source.getWidth();
        double sourceHeight = source.getHeight();
        double stripDestWidth = 3.0;
        int strips = (int) Math.ceil(rect.width() / stripDestWidth);
        double sourceStripWidth = sourceWidth / strips;

        for (int i = 0; i < strips; i++) {
            double pageX0 = rect.x() + i * stripDestWidth;
            double pageX1 = Math.min(rect.x() + rect.width(), pageX0 + stripDestWidth);
            double[] left = mapCurlX(pageX0, rect, forward, creasePageX, radius);
            double[] right = mapCurlX(pageX1, rect, forward, creasePageX, radius);

            double destX = Math.min(left[0], right[0]);
            double destWidth = Math.abs(right[0] - left[0]);
            if (destWidth < 0.3) {
                continue;
            }

            double sourceX = (pageX0 - rect.x()) / rect.width() * sourceWidth;
            gc.drawImage(source, sourceX, 0, sourceStripWidth, sourceHeight,
                    destX, rect.y(), destWidth, rect.height());

            // Curved-page shading: highlight on top of the curl, contact
            // shadow near the crease, darkened back side once folded over.
            double centerPageX = (pageX0 + pageX1) / 2;
            double[] mid = mapCurlX(centerPageX, rect, forward, creasePageX, radius);
            Color shade = null;
            if (mid[1] > 0) {
                shade = Color.rgb(18, 18, 24, 0.45);
            } else if (mid[2] >= 0) {
                double sine = Math.sin(mid[2]);
                shade = sine > 0.55
                        ? Color.rgb(255, 255, 255, 0.20 * (sine - 0.55) / 0.45)
                        : Color.rgb(0, 0, 0, 0.20 * (1 - sine));
            } else {
                double distanceToCrease = forward
                        ? creasePageX - centerPageX
                        : centerPageX - creasePageX;
                double alpha = 0.30 * Math.exp(-Math.max(0, distanceToCrease) / (rect.width() * 0.20));
                if (alpha > 0.01) {
                    shade = Color.rgb(0, 0, 0, alpha);
                }
            }
            if (shade != null) {
                gc.setFill(shade);
                gc.fillRect(destX, rect.y(), destWidth, rect.height());
            }
        }
    }

    /**
     * Maps an x position on the flat turning page to its curled screen x.
     * Returns {screenX, isBackSide (1/0), wrapAngle or -1 when flat}.
     * Backward turns are computed in mirrored coordinates so one model
     * serves both directions.
     */
    private double[] mapCurlX(double pageX, PageRect rect, boolean forward, double creasePageX, double radius) {
        double mirror = 2 * rect.x() + rect.width();
        double s = forward ? pageX : mirror - pageX;
        double creaseS = forward ? creasePageX : mirror - creasePageX;

        double screenS;
        double angle = -1;
        boolean backSide = false;
        double beyondCrease = s - creaseS;
        if (beyondCrease <= 0) {
            screenS = s;
        } else if (beyondCrease <= Math.PI * radius) {
            angle = beyondCrease / radius;
            screenS = creaseS - radius * Math.sin(angle);
            backSide = angle > Math.PI / 2;
        } else {
            angle = Math.PI;
            screenS = creaseS - (beyondCrease - Math.PI * radius);
            backSide = true;
        }

        double screenX = forward ? screenS : mirror - screenS;
        return new double[]{screenX, backSide ? 1 : 0, angle};
    }

    private double easeInOutCubic(double t) {
        return t < 0.5
                ? 4 * t * t * t
                : 1 - Math.pow(-2 * t + 2, 3) / 2;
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
    // Reading progress (persisted via the API, always off the FX thread)
    // ------------------------------------------------------------------

    /**
     * Saves the current page as the book's last-read page. Runs on a
     * dedicated single-thread executor (never blocks rendering or the FX
     * thread, and saves land in order). Saving the same page twice in a
     * row is skipped; a failed save clears that guard so leaving the
     * reader retries it. A save for a book deleted behind our back simply
     * fails with 404 and is reported, never resurrecting the book.
     */
    private void saveReadingProgressAsync(int pageNumberOneBased) {
        BookInfo currentBook = book;
        if (currentBook == null || currentBook.id() == null
                || pageNumberOneBased < 1
                || (totalPages > 0 && pageNumberOneBased > totalPages)) {
            return;
        }
        long bookId = currentBook.id();
        if (pageNumberOneBased == lastSavedProgressPage
                && Long.valueOf(bookId).equals(lastSavedProgressBookId)) {
            return;
        }
        lastSavedProgressBookId = bookId;
        lastSavedProgressPage = pageNumberOneBased;

        Task<BookInfo> task = new Task<>() {
            @Override
            protected BookInfo call() throws Exception {
                return apiClient.updateReadingProgress(bookId, pageNumberOneBased);
            }
        };

        task.setOnSucceeded(event -> {
            BookInfo updated = task.getValue();
            if (updated != null && book != null && Long.valueOf(bookId).equals(book.id())) {
                book = updated;
            }
            if (onProgressUpdated != null) {
                onProgressUpdated.accept(updated);
            }
        });
        task.setOnFailed(event -> {
            if (pageNumberOneBased == lastSavedProgressPage
                    && Long.valueOf(bookId).equals(lastSavedProgressBookId)) {
                lastSavedProgressPage = -1;
                lastSavedProgressBookId = null;
            }
            setStatus("Could not save reading progress on page " + pageNumberOneBased + ": "
                    + rootMessage(task.getException()));
        });

        progressExecutor.submit(task);
    }

    // ------------------------------------------------------------------
    // Bookmarks
    // ------------------------------------------------------------------

    private static final DateTimeFormatter BOOKMARK_DATE_FORMAT = DateTimeFormatter.ofPattern("d MMM yyyy");

    /** Loads the open book's bookmarks from the API (background thread). */
    private void fetchBookmarks() {
        if (book == null) {
            return;
        }
        long bookId = book.id();
        Task<List<BookmarkInfo>> task = new Task<>() {
            @Override
            protected List<BookmarkInfo> call() throws Exception {
                return apiClient.fetchBookmarks(bookId);
            }
        };

        task.setOnSucceeded(event -> {
            if (book == null || book.id() != bookId) {
                return; // a different book was opened meanwhile
            }
            bookmarks.clear();
            bookmarks.addAll(task.getValue());
            renderBookmarkRows();
            updateBookmarkToggle();
        });
        task.setOnFailed(event ->
                setStatus("Could not load bookmarks: " + rootMessage(task.getException())));

        new Thread(task, "bookflow-bookmark-loader").start();
    }

    /** Toggle button: adds a bookmark on the current page, or removes the existing one. */
    private void toggleBookmarkForCurrentPage() {
        if (book == null || document == null) {
            bookmarkToggle.setSelected(false);
            return;
        }
        long bookId = book.id();
        int pageNumber = currentPage + 1;

        if (bookmarkToggle.isSelected()) {
            Task<BookmarkInfo> task = new Task<>() {
                @Override
                protected BookmarkInfo call() throws Exception {
                    return apiClient.createBookmark(bookId, pageNumber);
                }
            };
            task.setOnRunning(event -> bookmarkToggle.setDisable(true));
            task.setOnSucceeded(event -> {
                bookmarkToggle.setDisable(false);
                bookmarks.add(task.getValue());
                renderBookmarkRows();
                updateBookmarkToggle();
                setStatus("Bookmarked page " + pageNumber + ".");
            });
            task.setOnFailed(event -> {
                bookmarkToggle.setDisable(false);
                bookmarkToggle.setSelected(false);
                setStatus("Could not bookmark page " + pageNumber + ": " + rootMessage(task.getException()));
            });
            new Thread(task, "bookflow-bookmark-create").start();
        } else {
            BookmarkInfo existing = bookmarks.stream()
                    .filter(candidate -> candidate.pageNumber() == pageNumber)
                    .findFirst()
                    .orElse(null);
            if (existing == null) {
                updateBookmarkToggle();
                return;
            }
            long bookmarkId = existing.id();
            Task<Void> task = new Task<>() {
                @Override
                protected Void call() throws Exception {
                    apiClient.deleteBookmark(bookId, bookmarkId);
                    return null;
                }
            };
            task.setOnRunning(event -> bookmarkToggle.setDisable(true));
            task.setOnSucceeded(event -> {
                bookmarkToggle.setDisable(false);
                bookmarks.removeIf(candidate -> candidate.id() != null && candidate.id() == bookmarkId);
                renderBookmarkRows();
                updateBookmarkToggle();
                setStatus("Removed bookmark on page " + pageNumber + ".");
            });
            task.setOnFailed(event -> {
                bookmarkToggle.setDisable(false);
                bookmarkToggle.setSelected(true);
                setStatus("Could not remove bookmark on page " + pageNumber + ": "
                        + rootMessage(task.getException()));
            });
            new Thread(task, "bookflow-bookmark-delete").start();
        }
    }

    private boolean isBookmarked(int pageNumber) {
        return bookmarks.stream().anyMatch(candidate -> candidate.pageNumber() == pageNumber);
    }

    private void updateBookmarkToggle() {
        bookmarkToggle.setSelected(isBookmarked(currentPage + 1));
    }

    /** Rebuilds the bookmarks panel rows; the row for the visible page is highlighted. */
    private void renderBookmarkRows() {
        bookmarkRowsBox.getChildren().clear();
        bookmarks.sort(Comparator.comparingInt(BookmarkInfo::pageNumber));

        boolean empty = bookmarks.isEmpty();
        bookmarksEmptyLabel.setVisible(empty);
        bookmarksEmptyLabel.setManaged(empty);

        for (BookmarkInfo bookmark : bookmarks) {
            String date = bookmark.createdAt() == null
                    ? "" : " · " + bookmark.createdAt().format(BOOKMARK_DATE_FORMAT);
            Button row = new Button("Page " + bookmark.pageNumber() + date);
            row.setMaxWidth(Double.MAX_VALUE);
            row.getStyleClass().add("bookmark-row");
            if (bookmark.pageNumber() == currentPage + 1) {
                row.getStyleClass().add("selected");
            }
            row.setOnAction(event -> showPage(bookmark.pageNumber() - 1));
            bookmarkRowsBox.getChildren().add(row);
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
        bookmarkToggle.setDisable(!hasDocument);
    }

    private String rootMessage(Throwable throwable) {
        Throwable current = throwable;
        while (current.getCause() != null) {
            current = current.getCause();
        }
        return current.getMessage() == null ? current.getClass().getSimpleName() : current.getMessage();
    }
}
