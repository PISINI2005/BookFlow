package com.bookflow.desktop;

import java.io.IOException;

import com.bookflow.BookFlowApplication;

import javafx.application.Application;
import javafx.geometry.Rectangle2D;
import javafx.scene.Scene;
import javafx.stage.Screen;
import javafx.stage.Stage;

/**
 * BookFlow desktop entry point (JavaFX).
 *
 * <p>Launching this class starts the existing Spring Boot backend
 * (port 8765) on a background daemon thread, waits until its API answers,
 * and then opens the JavaFX window. When the window closes the JVM exits
 * and the daemon backend thread dies with it.</p>
 *
 * <p>Run with: {@code mvn javafx:run}</p>
 */
public class BookFlowDesktopApplication extends Application {

    public static void main(String[] args) {
        // Reuse the backend's own main(): it creates the per-user data
        // folders (~/.bookflow) and then starts Spring Boot. Running it on
        // a daemon thread keeps the JavaFX "main" thread free to launch
        // the UI. If a backend is already running separately, this thread's
        // bind to port 8765 will fail harmlessly and the wait below will
        // simply talk to that already-running instance.
        Thread backendThread = new Thread(() -> {
            try {
                BookFlowApplication.main(new String[0]);
            } catch (IOException ex) {
                System.err.println("BookFlow backend failed to start: " + ex.getMessage());
            }
        }, "bookflow-backend");
        backendThread.setDaemon(true);
        backendThread.start();

        // Give Spring Boot a head start so the library screen can load
        // books on its first paint. If it is not up yet, the UI still
        // opens and shows a "backend offline" state with a Retry button.
        waitForBackend(new BookApiClient());

        launch(args);
    }

    /** Polls the REST API until it answers (max ~20 seconds). */
    private static void waitForBackend(BookApiClient client) {
        for (int attempt = 0; attempt < 40; attempt++) {
            if (client.isBackendReachable()) {
                return;
            }
            try {
                Thread.sleep(500);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    @Override
    public void start(Stage stage) throws IOException {
        LibraryView libraryView = new LibraryView(new BookApiClient());

        // Size the window to the usable screen area (never larger) and
        // center it, so header controls and the status bar stay on-screen
        // even on smaller/high-DPI displays.
        Rectangle2D bounds = Screen.getPrimary().getVisualBounds();
        double width = Math.min(1280, bounds.getWidth() - 40);
        double height = Math.min(800, bounds.getHeight() - 40);

        Scene scene = new Scene(libraryView.getRoot(), width, height);
        var css = getClass().getResource("/com/bookflow/desktop/style.css");
        if (css != null) {
            scene.getStylesheets().add(css.toExternalForm());
        }

        stage.setTitle("BookFlow");
        stage.setScene(scene);
        stage.setMinWidth(Math.min(960, width));
        stage.setMinHeight(Math.min(600, height));
        stage.setX(bounds.getMinX() + (bounds.getWidth() - width) / 2);
        stage.setY(bounds.getMinY() + (bounds.getHeight() - height) / 2);
        stage.show();
    }
}
