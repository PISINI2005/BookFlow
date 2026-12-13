package com.bookflow;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * BookFlow entry point.
 *
 * <p>Phase 1 boots a regular Spring Boot web application. Later, the
 * JavaFX desktop app will start this same Spring context programmatically
 * and shut it down when the desktop window closes.</p>
 */
@SpringBootApplication
public class BookFlowApplication {

    /** Per-user BookFlow data directory: {@code <user-home>/.bookflow}. */
    private static final Path DATA_DIR = Path.of(System.getProperty("user.home"), ".bookflow");

    /** Where uploaded PDFs are stored: {@code <user-home>/.bookflow/pdfs}. */
    private static final Path PDF_DIR = DATA_DIR.resolve("pdfs");

    /** Where generated cover thumbnails are stored: {@code <user-home>/.bookflow/covers}. */
    private static final Path COVER_DIR = DATA_DIR.resolve("covers");

    public static void main(String[] args) throws IOException {
        // SQLite cannot create missing parent directories itself, so make
        // sure the per-user data directory and the PDF storage folder
        // exist before Spring/Hibernate opens the database.
        // These paths must match application.properties
        // (${user.home}/.bookflow/..., never project-relative paths).
        Files.createDirectories(PDF_DIR);
        Files.createDirectories(COVER_DIR);

        SpringApplication.run(BookFlowApplication.class, args);
    }
}
