package com.bookflow.desktop;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

/**
 * Tiny HTTP client for the existing BookFlow REST API
 * ({@code http://127.0.0.1:8765/api/books}).
 *
 * <p>All methods block, so callers must invoke them from a background
 * thread (the UI uses JavaFX {@code Task}s) — never from the JavaFX
 * Application Thread.</p>
 */
public class BookApiClient {

    private static final String BASE_URL = "http://127.0.0.1:8765/api/books";

    private final HttpClient http;
    private final ObjectMapper mapper;

    public BookApiClient() {
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();
        this.mapper = new ObjectMapper().registerModule(new JavaTimeModule());
    }

    /** True when the backend API answers with HTTP 200 on the book list. */
    public boolean isBackendReachable() {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(BASE_URL))
                    .timeout(Duration.ofSeconds(2))
                    .GET()
                    .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            return response.statusCode() == 200;
        } catch (IOException | InterruptedException ex) {
            if (ex instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return false;
        }
    }

    /** GET /api/books — all books, newest first (backend order). */
    public List<BookInfo> fetchBooks() throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(BASE_URL))
                .timeout(Duration.ofSeconds(10))
                .header("Accept", "application/json")
                .GET()
                .build();

        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IOException("Backend returned HTTP " + response.statusCode() + " while loading books.");
        }
        return mapper.readValue(response.body(), new TypeReference<List<BookInfo>>() {
        });
    }

    /** POST /api/books — uploads one PDF as multipart form data. */
    public BookInfo uploadPdf(Path pdfFile) throws IOException, InterruptedException {
        String boundary = "----BookFlowBoundary" + UUID.randomUUID();
        String safeFileName = pdfFile.getFileName().toString().replace("\"", "_");

        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.write(("--" + boundary + "\r\n").getBytes(StandardCharsets.UTF_8));
        body.write(("Content-Disposition: form-data; name=\"file\"; filename=\""
                + safeFileName + "\"\r\n").getBytes(StandardCharsets.UTF_8));
        body.write("Content-Type: application/pdf\r\n\r\n".getBytes(StandardCharsets.UTF_8));
        body.write(Files.readAllBytes(pdfFile));
        body.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));

        HttpRequest request = HttpRequest.newBuilder(URI.create(BASE_URL))
                .timeout(Duration.ofSeconds(60))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray()))
                .build();

        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 201) {
            throw new IOException("Upload failed (HTTP " + response.statusCode() + "): "
                    + extractErrorMessage(response.body()));
        }
        return mapper.readValue(response.body(), BookInfo.class);
    }

    /**
     * GET /api/books/{id}/file — downloads the original PDF bytes for the
     * reader. The frontend only ever sees the document content, never a
     * server filesystem path.
     */
    public byte[] downloadPdfBytes(long bookId) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(BASE_URL + "/" + bookId + "/file"))
                .timeout(Duration.ofSeconds(60))
                .GET()
                .build();

        HttpResponse<byte[]> response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
        if (response.statusCode() != 200) {
            String errorBody = new String(response.body(), StandardCharsets.UTF_8);
            throw new IOException("Download failed (HTTP " + response.statusCode() + "): "
                    + extractErrorMessage(errorBody));
        }
        return response.body();
    }

    /** POST /api/books/{id}/opened — records that the book was opened (updates last-opened time). */
    public BookInfo markBookOpened(long bookId) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(BASE_URL + "/" + bookId + "/opened"))
                .timeout(Duration.ofSeconds(10))
                .POST(HttpRequest.BodyPublishers.noBody())
                .build();

        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IOException("Could not record open (HTTP " + response.statusCode() + "): "
                    + extractErrorMessage(response.body()));
        }
        return mapper.readValue(response.body(), BookInfo.class);
    }

    /**
     * PUT /api/books/{id}/progress — saves the last-read page (1-based).
     * Returns the backend-confirmed book (with updated progress fields).
     * Throws on HTTP 404 when the book no longer exists.
     */
    public BookInfo updateReadingProgress(long bookId, int pageNumber)
            throws IOException, InterruptedException {
        String jsonBody = mapper.writeValueAsString(java.util.Map.of("pageNumber", pageNumber));

        HttpRequest request = HttpRequest.newBuilder(URI.create(BASE_URL + "/" + bookId + "/progress"))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(jsonBody))
                .build();

        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IOException("Could not save reading progress (HTTP " + response.statusCode() + "): "
                    + extractErrorMessage(response.body()));
        }
        return mapper.readValue(response.body(), BookInfo.class);
    }

    /** PATCH /api/books/{id}/favorite — toggles the book's favorite state. */
    public BookInfo toggleFavorite(long bookId) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(BASE_URL + "/" + bookId + "/favorite"))
                .timeout(Duration.ofSeconds(10))
                .method("PATCH", HttpRequest.BodyPublishers.noBody())
                .build();

        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IOException("Could not update favorite (HTTP " + response.statusCode() + "): "
                    + extractErrorMessage(response.body()));
        }
        return mapper.readValue(response.body(), BookInfo.class);
    }

    /** GET /api/books/{bookId}/bookmarks — the book's bookmarks in page order. */
    public List<BookmarkInfo> fetchBookmarks(long bookId) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(
                        URI.create(BASE_URL + "/" + bookId + "/bookmarks"))
                .timeout(Duration.ofSeconds(10))
                .header("Accept", "application/json")
                .GET()
                .build();

        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IOException("Backend returned HTTP " + response.statusCode()
                    + " while loading bookmarks.");
        }
        return mapper.readValue(response.body(), new TypeReference<List<BookmarkInfo>>() {
        });
    }

    /** POST /api/books/{bookId}/bookmarks — bookmarks a 1-based page of the book. */
    public BookmarkInfo createBookmark(long bookId, int pageNumber) throws IOException, InterruptedException {
        String jsonBody = mapper.writeValueAsString(java.util.Map.of("pageNumber", pageNumber));

        HttpRequest request = HttpRequest.newBuilder(
                        URI.create(BASE_URL + "/" + bookId + "/bookmarks"))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody))
                .build();

        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 201) {
            throw new IOException("Bookmark failed (HTTP " + response.statusCode() + "): "
                    + extractErrorMessage(response.body()));
        }
        return mapper.readValue(response.body(), BookmarkInfo.class);
    }

    /**
     * DELETE /api/books/{id} — deletes the book, its PDF file, and its cover
     * thumbnail. The backend responds HTTP 204 on success.
     */
    public void deleteBook(long bookId) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(BASE_URL + "/" + bookId))
                .timeout(Duration.ofSeconds(30))
                .DELETE()
                .build();

        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 204) {
            throw new IOException("Delete failed (HTTP " + response.statusCode() + "): "
                    + extractErrorMessage(response.body()));
        }
    }

    /** DELETE /api/books/{bookId}/bookmarks/{bookmarkId} — removes one bookmark. */
    public void deleteBookmark(long bookId, long bookmarkId) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(
                        URI.create(BASE_URL + "/" + bookId + "/bookmarks/" + bookmarkId))
                .timeout(Duration.ofSeconds(10))
                .DELETE()
                .build();

        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 204) {
            throw new IOException("Delete bookmark failed (HTTP " + response.statusCode() + "): "
                    + extractErrorMessage(response.body()));
        }
    }

    /**
     * GET /api/books/{id}/cover — downloads the generated cover thumbnail
     * (PNG bytes), or returns {@code null} when the book has no cover (404),
     * in which case the UI shows its default cover.
     */
    public byte[] getCoverBytes(long bookId) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(BASE_URL + "/" + bookId + "/cover"))
                .timeout(Duration.ofSeconds(15))
                .GET()
                .build();

        HttpResponse<byte[]> response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
        if (response.statusCode() == 404) {
            return null;
        }
        if (response.statusCode() != 200) {
            throw new IOException("Cover download failed (HTTP " + response.statusCode() + ").");
        }
        return response.body();
    }

    /** Pulls the "message" field out of the backend's JSON error body, if present. */
    private String extractErrorMessage(String responseBody) {
        try {
            var node = mapper.readTree(responseBody);
            if (node.hasNonNull("message")) {
                return node.get("message").asText();
            }
        } catch (IOException ignored) {
            // Not JSON — fall through to the raw body.
        }
        return responseBody == null ? "" : responseBody.trim();
    }
}
