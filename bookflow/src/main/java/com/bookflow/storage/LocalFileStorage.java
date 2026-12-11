package com.bookflow.storage;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.NoSuchElementException;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Stores PDF files on the local filesystem.
 *
 * <p>PDF binaries are deliberately NOT stored in SQLite (that would bloat
 * the database and complicate backups). The database only keeps the stored
 * file name; this service owns everything to do with disk paths.</p>
 */
@Service
public class LocalFileStorage {

    private final Path rootLocation;

    public LocalFileStorage(
            @Value("${bookflow.storage.path:${user.home}/.bookflow/pdfs}") String storagePath) {
        this.rootLocation = Paths.get(storagePath).toAbsolutePath().normalize();
        try {
            Files.createDirectories(rootLocation);
        } catch (IOException ex) {
            throw new IllegalStateException("Could not create PDF storage directory: " + rootLocation, ex);
        }
    }

    /**
     * Writes the uploaded PDF under our generated stored file name
     * (never under a user-supplied path). Fails if the target already
     * exists instead of silently overwriting another book's file.
     *
     * @return the stored file name that was written
     */
    public String store(InputStream content, String storedFileName) throws IOException {
        Path target = resolve(storedFileName);
        Files.copy(content, target);
        return storedFileName;
    }

    /**
     * Returns the path of a previously stored PDF.
     *
     * @throws NoSuchElementException if the file no longer exists on disk
     */
    public Path load(String storedFileName) {
        Path path = resolve(storedFileName);
        if (!Files.isRegularFile(path)) {
            // Generic message on purpose: internal file names/paths must
            // never leak into API error responses.
            throw new NoSuchElementException("Stored PDF file not found.");
        }
        return path;
    }

    /** Deletes a stored PDF if present. */
    public boolean delete(String storedFileName) throws IOException {
        return Files.deleteIfExists(resolve(storedFileName));
    }

    /**
     * Resolves a stored file name inside the storage root and rejects any
     * name that would escape it (path traversal protection).
     */
    private Path resolve(String storedFileName) {
        if (storedFileName == null || storedFileName.isBlank()
                || storedFileName.contains("/") || storedFileName.contains("\\")) {
            throw new IllegalArgumentException("Invalid stored file name.");
        }
        Path resolved = rootLocation.resolve(storedFileName).normalize();
        if (!resolved.startsWith(rootLocation)) {
            throw new IllegalArgumentException("Invalid stored file name.");
        }
        return resolved;
    }
}
