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
