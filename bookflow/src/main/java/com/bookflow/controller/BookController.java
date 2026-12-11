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
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.util.UriComponentsBuilder;

import com.bookflow.dto.BookResponse;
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
