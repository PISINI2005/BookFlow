package com.bookflow.service;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import com.bookflow.entity.Book;
import com.bookflow.repository.BookRepository;
import com.bookflow.storage.LocalFileStorage;

import jakarta.persistence.EntityNotFoundException;

/**
 * Business logic for the book library: validating and importing PDFs,
 * fetching books, and deleting books together with their files.
 *
 * <p>Controllers stay thin and delegate here; PDFBox parsing lives here
 * (not in the JavaFX UI) so rendering/parsing can evolve independently
 * of the desktop screens.</p>
 */
@Service
public class BookService {

    private static final Logger log = LoggerFactory.getLogger(BookService.class);

    /** Every real PDF file starts with this header. */
    private static final byte[] PDF_HEADER = {'%', 'P', 'D', 'F', '-'};

    /** Matches the title/file-name column length in {@link Book}. */
    private static final int MAX_TEXT_LENGTH = 512;

    private final BookRepository bookRepository;
    private final LocalFileStorage storage;

    public BookService(BookRepository bookRepository, LocalFileStorage storage) {
        this.bookRepository = bookRepository;
        this.storage = storage;
    }

    /**
     * Validates an uploaded PDF, stores it on disk, counts its pages with
     * PDFBox, and saves its metadata in SQLite.
     *
     * @throws IllegalArgumentException if the file is empty or not a valid PDF (HTTP 400)
     * @throws IOException              if reading the upload or writing to disk fails
     */
    @Transactional
    public Book uploadBook(MultipartFile file) throws IOException {
        String originalFileName = validateAndGetSafeFileName(file);

        byte[] content = file.getBytes();
        validatePdfHeader(content);

        // Parse with PDFBox *before* touching disk/DB so a corrupt file
        // is rejected early and nothing half-written is left behind.
        String pdfTitle;
        int pageCount;
        try (PDDocument document = Loader.loadPDF(content)) {
            pageCount = document.getNumberOfPages();
            if (pageCount <= 0) {
                throw new IllegalArgumentException("Uploaded PDF has no pages.");
            }
            pdfTitle = document.getDocumentInformation().getTitle();
        } catch (IOException ex) {
            throw new IllegalArgumentException("Uploaded file is not a readable PDF.", ex);
        }

        String title = resolveTitle(pdfTitle, originalFileName);
        String storedFileName = UUID.randomUUID() + ".pdf";

        storage.store(new ByteArrayInputStream(content), storedFileName);

        Book book = new Book();
        book.setTitle(title);
        book.setOriginalFileName(originalFileName);
        book.setStoredFileName(storedFileName);
        book.setPageCount(pageCount);
        book.setFileSizeBytes(file.getSize());

        try {
            return bookRepository.save(book);
        } catch (RuntimeException ex) {
            // Compensation: don't leave an orphan PDF behind if the
            // metadata insert fails.
            try {
                storage.delete(storedFileName);
            } catch (IOException cleanupEx) {
                log.warn("Could not clean up PDF {} after database insert failed", storedFileName, cleanupEx);
            }
            throw ex;
        }
    }

    /** All books, newest first. */
    @Transactional(readOnly = true)
    public List<Book> listBooks() {
        return bookRepository.findAllByOrderByCreatedAtDesc();
    }

    /**
     * @throws EntityNotFoundException if no book has this id (HTTP 404)
     */
    @Transactional(readOnly = true)
    public Book getBook(Long id) {
        return bookRepository.findById(id)
                .orElseThrow(() -> new EntityNotFoundException("Book not found with id: " + id));
    }

    /**
     * Locates the stored PDF file for a book.
     *
     * @throws EntityNotFoundException if the book does not exist
     * @throws java.util.NoSuchElementException if the PDF file is missing on disk
     */
    @Transactional(readOnly = true)
    public Path getBookFile(Long id) {
        Book book = getBook(id);
        return storage.load(book.getStoredFileName());
    }

    /**
     * Deletes the book metadata and its PDF file. The metadata delete is
     * the source of truth: if removing the file from disk fails we log it
     * (leaving an orphan file to clean up later) instead of failing the
     * whole request after the database row is already gone.
     *
     * @throws EntityNotFoundException if the book does not exist
     */
    @Transactional
    public void deleteBook(Long id) {
        Book book = getBook(id);

        bookRepository.delete(book);

        try {
            boolean removed = storage.delete(book.getStoredFileName());
            if (!removed) {
                log.warn("Book {} deleted but its PDF file {} was already missing", id, book.getStoredFileName());
            }
        } catch (IOException ex) {
            log.error("Book {} deleted but its PDF file {} could not be removed", id, book.getStoredFileName(), ex);
        }
    }

    // ------------------------------------------------------------------
    // Validation helpers
    // ------------------------------------------------------------------

    /**
     * Validates the upload and returns a safe (base) file name.
     * The original name is only ever used as display metadata — never as
     * a filesystem path — but we strip any directory parts a client may
     * have sent anyway (e.g. "C:\Users\...\book.pdf" → "book.pdf").
     */
    private String validateAndGetSafeFileName(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("Uploaded file must not be empty.");
        }

        String safeFileName = baseFileName(file.getOriginalFilename());
        if (safeFileName == null || !safeFileName.toLowerCase(Locale.ROOT).endsWith(".pdf")) {
            throw new IllegalArgumentException("Only PDF files are supported.");
        }

        // Content-Type is only advisory (clients can lie about it, and
        // some send application/octet-stream). The %PDF- header check
        // plus the real PDFBox parse below are the authoritative tests.
        String contentType = file.getContentType();
        if (contentType != null
                && !contentType.equalsIgnoreCase("application/pdf")
                && !contentType.equalsIgnoreCase("application/octet-stream")) {
            throw new IllegalArgumentException("Only PDF files are supported.");
        }

        return truncate(safeFileName, MAX_TEXT_LENGTH);
    }

    /** Strips any directory portion, treating both '/' and '\' as separators. */
    private String baseFileName(String rawFileName) {
        if (rawFileName == null || rawFileName.isBlank()) {
            return null;
        }
        String normalized = rawFileName.replace('\\', '/');
        int lastSeparator = normalized.lastIndexOf('/');
        String baseName = lastSeparator >= 0 ? normalized.substring(lastSeparator + 1) : normalized;
        return baseName.isBlank() ? null : baseName.trim();
    }

    private void validatePdfHeader(byte[] content) {
        if (content.length < PDF_HEADER.length) {
            throw new IllegalArgumentException("Uploaded file is not a valid PDF.");
        }
        for (int i = 0; i < PDF_HEADER.length; i++) {
            if (content[i] != PDF_HEADER[i]) {
                throw new IllegalArgumentException("Uploaded file is not a valid PDF.");
            }
        }
    }

    /**
     * Uses the PDF metadata title when present (whitespace collapsed),
     * otherwise falls back to the file name without the ".pdf" suffix.
     */
    private String resolveTitle(String pdfTitle, String originalFileName) {
        if (pdfTitle != null && !pdfTitle.isBlank()) {
            return truncate(pdfTitle.replaceAll("\\s+", " ").trim(), MAX_TEXT_LENGTH);
        }
        if (originalFileName.toLowerCase(Locale.ROOT).endsWith(".pdf")) {
            return originalFileName.substring(0, originalFileName.length() - ".pdf".length());
        }
        return originalFileName;
    }

    private String truncate(String text, int maxLength) {
        return text.length() > maxLength ? text.substring(0, maxLength) : text;
    }
}
