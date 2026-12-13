package com.bookflow.storage;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.NoSuchElementException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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

    private static final Logger log = LoggerFactory.getLogger(LocalFileStorage.class);

    private final Path rootLocation;
    private final Path coversLocation;

    public LocalFileStorage(
            @Value("${bookflow.storage.path:${user.home}/.bookflow/pdfs}") String storagePath,
            @Value("${bookflow.covers.path:${user.home}/.bookflow/covers}") String coversPath) {
        this.rootLocation = Paths.get(storagePath).toAbsolutePath().normalize();
        this.coversLocation = Paths.get(coversPath).toAbsolutePath().normalize();
        try {
            Files.createDirectories(rootLocation);
            Files.createDirectories(coversLocation);
        } catch (IOException ex) {
            throw new IllegalStateException("Could not create BookFlow storage directories: " + rootLocation, ex);
        }
        log.info("PDF storage directory: {} | Covers directory: {}", rootLocation, coversLocation);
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

    /** Cover file name for a book, derived from its stored PDF name (uuid.pdf → uuid.png). */
    public String coverFileNameFor(String storedFileName) {
        if (storedFileName.toLowerCase().endsWith(".pdf")) {
            return storedFileName.substring(0, storedFileName.length() - ".pdf".length()) + ".png";
        }
        return storedFileName + ".png";
    }

    /** Absolute path a cover file is (or would be) stored at — used for logging. */
    public Path coverPathFor(String coverFileName) {
        return resolveIn(coversLocation, coverFileName);
    }

    /** Writes a generated cover thumbnail (PNG bytes) into the covers folder. */
    public void storeCover(String coverFileName, byte[] pngBytes) throws IOException {
        Files.write(resolveIn(coversLocation, coverFileName), pngBytes);
    }

    /**
     * Returns the path of a previously stored cover thumbnail.
     *
     * @throws NoSuchElementException if the cover does not exist on disk
     */
    public Path loadCover(String coverFileName) {
        Path path = resolveIn(coversLocation, coverFileName);
        if (!Files.isRegularFile(path)) {
            throw new NoSuchElementException("Stored cover file not found.");
        }
        return path;
    }

    /** Deletes a stored cover thumbnail if present. */
    public boolean deleteCover(String coverFileName) throws IOException {
        return Files.deleteIfExists(resolveIn(coversLocation, coverFileName));
    }

    /**
     * Resolves a stored file name inside the storage root and rejects any
     * name that would escape it (path traversal protection).
     */
    private Path resolve(String storedFileName) {
        return resolveIn(rootLocation, storedFileName);
    }

    private Path resolveIn(Path root, String fileName) {
        if (fileName == null || fileName.isBlank()
                || fileName.contains("/") || fileName.contains("\\")) {
            throw new IllegalArgumentException("Invalid stored file name.");
        }
        Path resolved = root.resolve(fileName).normalize();
        if (!resolved.startsWith(root)) {
            throw new IllegalArgumentException("Invalid stored file name.");
        }
        return resolved;
    }
}
