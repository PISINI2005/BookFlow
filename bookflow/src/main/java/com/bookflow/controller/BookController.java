package com.bookflow.controller;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.util.List;

import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.util.UriComponentsBuilder;

import com.bookflow.dto.BookResponse;
import com.bookflow.dto.UpdateReadingProgressRequest;
import com.bookflow.entity.Book;
import com.bookflow.service.BookService;

/**
 * REST API for the book library. Thin layer: delegates all work to
 * {@link BookService} and only translates between HTTP and DTOs.
 *
 * <p>Base path: {@code /api/books} (listening on 127.0.0.1:8765 only).</p>
 */
@RestController
@RequestMapping("/api/books")
public class BookController {

    private final BookService bookService;

    public BookController(BookService bookService) {
        this.bookService = bookService;
    }

    /**
     * Uploads a PDF file (multipart field named {@code file}).
     * <p>POST /api/books → 201 Created with the book JSON</p>
     */
    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<BookResponse> uploadBook(@RequestParam("file") MultipartFile file,
            UriComponentsBuilder uriBuilder) throws IOException {
        Book saved = bookService.uploadBook(file);
        URI location = uriBuilder.path("/api/books/{id}").buildAndExpand(saved.getId()).toUri();
        return ResponseEntity.created(location).body(BookResponse.from(saved));
    }

    /** Lists all books, newest first. GET /api/books */
    @GetMapping
    public List<BookResponse> listBooks() {
        return bookService.listBooks().stream()
                .map(BookResponse::from)
                .toList();
    }

    /** Gets one book's metadata. GET /api/books/{id} */
    @GetMapping("/{id}")
    public BookResponse getBook(@PathVariable Long id) {
        return BookResponse.from(bookService.getBook(id));
    }

    /** Lists favorite books only. GET /api/books/favorites */
    @GetMapping("/favorites")
    public List<BookResponse> listFavorites() {
        return bookService.listFavorites().stream()
                .map(BookResponse::from)
                .toList();
    }

    /** Lists opened books, most recently opened first. GET /api/books/recent */
    @GetMapping("/recent")
    public List<BookResponse> listRecentBooks() {
        return bookService.listRecentBooks().stream()
                .map(BookResponse::from)
                .toList();
    }

    /**
     * Lists books with saved, unfinished progress, most recently read first.
     * GET /api/books/continue-reading
     */
    @GetMapping("/continue-reading")
    public List<BookResponse> listContinueReadingBooks() {
        return bookService.listContinueReadingBooks().stream()
                .map(BookResponse::from)
                .toList();
    }

    /**
     * Saves the last-read page (1-based) for a book.
     * PUT /api/books/{id}/progress with {@code {"pageNumber": 5}} → the updated book JSON
     */
    @PutMapping("/{id}/progress")
    public BookResponse updateReadingProgress(@PathVariable Long id,
            @RequestBody(required = false) UpdateReadingProgressRequest request) {
        Integer pageNumber = request == null ? null : request.pageNumber();
        return BookResponse.from(bookService.updateReadingProgress(id, pageNumber));
    }

    /**
     * Records that a book was opened, updating its last-opened timestamp.
     * POST /api/books/{id}/opened → the updated book JSON
     */
    @PostMapping("/{id}/opened")
    public BookResponse markBookOpened(@PathVariable Long id) {
        return BookResponse.from(bookService.markBookOpened(id));
    }

    /**
     * Toggles a book's favorite state. PATCH /api/books/{id}/favorite → the updated book JSON
     */
    @PatchMapping("/{id}/favorite")
    public BookResponse toggleFavorite(@PathVariable Long id) {
        return BookResponse.from(bookService.toggleFavorite(id));
    }

    /**
     * Streams the stored PDF for inline reading in the desktop reader.
     * GET /api/books/{id}/file
     */
    @GetMapping("/{id}/file")
    public ResponseEntity<Resource> getBookFile(@PathVariable Long id) {
        Book book = bookService.getBook(id);
        Path pdfPath = bookService.getBookFile(id);
        Resource resource = new FileSystemResource(pdfPath);

        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "inline; filename=\"" + safeHeaderFileName(book.getOriginalFileName()) + "\"")
                .body(resource);
    }

    /**
     * Returns the generated cover thumbnail (PNG) for a book, if one exists.
     * GET /api/books/{id}/cover → 200 image/png, or 404 when no cover was generated
     */
    @GetMapping("/{id}/cover")
    public ResponseEntity<Resource> getBookCover(@PathVariable Long id) {
        Path coverPath = bookService.getBookCoverFile(id);
        Resource resource = new FileSystemResource(coverPath);

        return ResponseEntity.ok()
                .contentType(MediaType.IMAGE_PNG)
                .header(HttpHeaders.CACHE_CONTROL, "private, max-age=86400")
                .body(resource);
    }

    /** Deletes a book and its PDF file. DELETE /api/books/{id} → 204 No Content */
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteBook(@PathVariable Long id) {
        bookService.deleteBook(id);
    }

    /**
     * A file name coming from PDF metadata/original upload must not be
     * able to break the Content-Disposition header (quotes, CR/LF).
     */
    private String safeHeaderFileName(String fileName) {
        return fileName.replaceAll("[\"\\r\\n]", "_");
    }
}
