package com.bookflow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import com.bookflow.repository.BookRepository;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Phase 1 backend tests: PDF upload/validation, listing, get-by-id,
 * download, and delete via the real REST API against a throwaway
 * SQLite database and storage folder under {@code target/}.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:sqlite:./target/bookflow-test.db",
        "bookflow.storage.path=./target/test-pdfs",
        "bookflow.covers.path=./target/test-covers",
        "spring.jpa.show-sql=false",
        "server.port=0"
})
@AutoConfigureMockMvc
class BookApiIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private BookRepository bookRepository;

    @Value("${bookflow.storage.path}")
    private String storagePath;

    @Value("${bookflow.covers.path}")
    private String coversPath;

    private Path testPdfsDir;
    private Path testCoversDir;

    @BeforeEach
    void cleanState() throws IOException {
        bookRepository.deleteAll();
        testPdfsDir = cleanDirectory(Path.of(storagePath));
        testCoversDir = cleanDirectory(Path.of(coversPath));
    }

    private Path cleanDirectory(Path directory) throws IOException {
        if (Files.isDirectory(directory)) {
            try (Stream<Path> files = Files.list(directory)) {
                files.forEach(path -> {
                    try {
                        Files.deleteIfExists(path);
                    } catch (IOException ex) {
                        throw new RuntimeException(ex);
                    }
                });
            }
        }
        Files.createDirectories(directory);
        return directory;
    }

    // ------------------------------------------------------------------
    // Upload
    // ------------------------------------------------------------------

    @Test
    void uploadPdf_savesBookAndFileAndReturns201() throws Exception {
        MvcResult result = upload(createPdfBytes("Test Book"), "test.pdf")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").isNumber())
                .andExpect(jsonPath("$.title").value("Test Book"))
                .andExpect(jsonPath("$.originalFileName").value("test.pdf"))
                .andExpect(jsonPath("$.pageCount").value(1))
                .andReturn();

        long id = extractId(result);
        assertThat(bookRepository.count()).isEqualTo(1);
        var saved = bookRepository.findById(id).orElseThrow();
        assertThat(Files.isRegularFile(testPdfsDir.resolve(saved.getStoredFileName()))).isTrue();
    }

    @Test
    void uploadNonPdf_rejectedWith400() throws Exception {
        byte[] notAPdf = "this is plain text, not a pdf".getBytes(StandardCharsets.UTF_8);

        upload(notAPdf, "notes.pdf")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));

        assertThat(bookRepository.count()).isZero();
    }

    @Test
    void uploadWrongExtension_rejectedWith400() throws Exception {
        upload(createPdfBytes("Sneaky"), "book.txt")
                .andExpect(status().isBadRequest());

        assertThat(bookRepository.count()).isZero();
    }

    @Test
    void uploadCorruptPdf_rejectedWith400() throws Exception {
        byte[] corrupt = "%PDF-1.4\n%% garbage, no valid structure here".getBytes(StandardCharsets.UTF_8);

        upload(corrupt, "corrupt.pdf")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));

        assertThat(bookRepository.count()).isZero();
    }

    // ------------------------------------------------------------------
    // List / get / download
    // ------------------------------------------------------------------

    @Test
    void listBooks_returnsNewestFirst() throws Exception {
        upload(createPdfBytes("First Book"), "first.pdf").andExpect(status().isCreated());
        upload(createPdfBytes("Second Book"), "second.pdf").andExpect(status().isCreated());

        mockMvc.perform(get("/api/books"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].title").value("Second Book"))
                .andExpect(jsonPath("$[1].title").value("First Book"));
    }

    @Test
    void getBookById_returnsBook() throws Exception {
        MvcResult result = upload(createPdfBytes("Solo Book"), "solo.pdf")
                .andExpect(status().isCreated())
                .andReturn();
        long id = extractId(result);

        mockMvc.perform(get("/api/books/{id}", id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id))
                .andExpect(jsonPath("$.title").value("Solo Book"));
    }

    @Test
    void getUnknownBook_returns404Json() throws Exception {
        mockMvc.perform(get("/api/books/{id}", 999999L))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.error").value("Not Found"));
    }

    @Test
    void downloadPdf_returnsPdfContent() throws Exception {
        MvcResult result = upload(createPdfBytes("Download Me"), "download.pdf")
                .andExpect(status().isCreated())
                .andReturn();
        long id = extractId(result);

        MvcResult download = mockMvc.perform(get("/api/books/{id}/file", id))
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.APPLICATION_PDF))
                .andReturn();

        assertThat(download.getResponse().getContentAsByteArray())
                .startsWith("%PDF-".getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void downloadMissingStoredFile_returns404() throws Exception {
        MvcResult result = upload(createPdfBytes("Soon Missing"), "missing.pdf")
                .andExpect(status().isCreated())
                .andReturn();
        long id = extractId(result);

        // Simulate the PDF disappearing from disk behind the app's back.
        var saved = bookRepository.findById(id).orElseThrow();
        Files.delete(testPdfsDir.resolve(saved.getStoredFileName()));

        mockMvc.perform(get("/api/books/{id}/file", id))
                .andExpect(status().isNotFound());
    }

    // ------------------------------------------------------------------
    // Delete
    // ------------------------------------------------------------------

    @Test
    void deleteBook_removesBookAndStoredFile() throws Exception {
        MvcResult result = upload(createPdfBytes("Delete Me"), "delete.pdf")
                .andExpect(status().isCreated())
                .andReturn();
        long id = extractId(result);
        var saved = bookRepository.findById(id).orElseThrow();
        Path storedFile = testPdfsDir.resolve(saved.getStoredFileName());
        assertThat(Files.isRegularFile(storedFile)).isTrue();

        mockMvc.perform(delete("/api/books/{id}", id))
                .andExpect(status().isNoContent());

        assertThat(bookRepository.findById(id)).isEmpty();
        assertThat(Files.exists(storedFile)).isFalse();

        mockMvc.perform(get("/api/books/{id}", id))
                .andExpect(status().isNotFound());
    }

    // ------------------------------------------------------------------
    // Covers
    // ------------------------------------------------------------------

    @Test
    void uploadGeneratesCoverAndServesPng() throws Exception {
        long bookId = uploadAndGetId(createPdfBytes("Covered"), "covered.pdf");
        var saved = bookRepository.findById(bookId).orElseThrow();
        Path coverFile = testCoversDir.resolve(saved.getStoredFileName().replace(".pdf", ".png"));
        assertThat(Files.isRegularFile(coverFile)).isTrue();
        assertThat(coverFile.toAbsolutePath().getParent())
                .isEqualTo(testCoversDir.toAbsolutePath());

        MvcResult cover = mockMvc.perform(get("/api/books/{id}/cover", bookId))
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.IMAGE_PNG))
                .andReturn();

        byte[] png = cover.getResponse().getContentAsByteArray();
        assertThat(png[0]).isEqualTo((byte) 0x89);
        assertThat(png[1]).isEqualTo((byte) 'P');
        assertThat(png[2]).isEqualTo((byte) 'N');
        assertThat(png[3]).isEqualTo((byte) 'G');
    }

    @Test
    void deleteBookRemovesCoverFile() throws Exception {
        long bookId = uploadAndGetId(createPdfBytes("Soon Gone"), "soon-gone.pdf");
        var saved = bookRepository.findById(bookId).orElseThrow();
        Path coverFile = testCoversDir.resolve(saved.getStoredFileName().replace(".pdf", ".png"));
        assertThat(Files.isRegularFile(coverFile)).isTrue();

        mockMvc.perform(delete("/api/books/{id}", bookId))
                .andExpect(status().isNoContent());

        assertThat(Files.exists(coverFile)).isFalse();
    }

    // ------------------------------------------------------------------
    // Bookmarks
    // ------------------------------------------------------------------

    @Test
    void createListAndDeleteBookmark() throws Exception {
        long bookId = uploadAndGetId(createPdfBytes("Bookmarkable"), "bookmarkable.pdf");

        MvcResult created = mockMvc.perform(post("/api/books/{id}/bookmarks", bookId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"pageNumber\":1}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.bookId").value(bookId))
                .andExpect(jsonPath("$.pageNumber").value(1))
                .andExpect(jsonPath("$.createdAt").isNotEmpty())
                .andReturn();
        long bookmarkId = new ObjectMapper().readTree(created.getResponse().getContentAsString())
                .get("id").asLong();

        mockMvc.perform(get("/api/books/{id}/bookmarks", bookId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(bookmarkId))
                .andExpect(jsonPath("$[0].pageNumber").value(1));

        mockMvc.perform(delete("/api/books/{bookId}/bookmarks/{bookmarkId}", bookId, bookmarkId))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/books/{id}/bookmarks", bookId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    void duplicateBookmarkRejectedWith400() throws Exception {
        long bookId = uploadAndGetId(createPdfBytes("Dupe"), "dupe.pdf");

        mockMvc.perform(post("/api/books/{id}/bookmarks", bookId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"pageNumber\":1}"))
                .andExpect(status().isCreated());

        mockMvc.perform(post("/api/books/{id}/bookmarks", bookId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"pageNumber\":1}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));
    }

    @Test
    void bookmarkBeyondPageCountRejectedWith400() throws Exception {
        long bookId = uploadAndGetId(createPdfBytes("Short"), "short.pdf");

        mockMvc.perform(post("/api/books/{id}/bookmarks", bookId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"pageNumber\":99}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void bookmarkForUnknownBookReturns404() throws Exception {
        mockMvc.perform(post("/api/books/{id}/bookmarks", 999999L)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"pageNumber\":1}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404));

        mockMvc.perform(get("/api/books/{id}/bookmarks", 999999L))
                .andExpect(status().isNotFound());
    }

    // ------------------------------------------------------------------
    // Favorites
    // ------------------------------------------------------------------

    @Test
    void newBookIsNotFavoriteAndHasNeverBeenOpened() throws Exception {
        long bookId = uploadAndGetId(createPdfBytes("Fresh"), "fresh.pdf");

        mockMvc.perform(get("/api/books/{id}", bookId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.favorite").value(false))
                .andExpect(jsonPath("$.lastOpenedAt").doesNotExist());

        var saved = bookRepository.findById(bookId).orElseThrow();
        assertThat(saved.isFavorite()).isFalse();
        assertThat(saved.getLastOpenedAt()).isNull();
    }

    @Test
    void toggleFavorite_persistsAndFlipsBothWays() throws Exception {
        long bookId = uploadAndGetId(createPdfBytes("Star Me"), "star.pdf");

        mockMvc.perform(patch("/api/books/{id}/favorite", bookId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.favorite").value(true));
        assertThat(bookRepository.findById(bookId).orElseThrow().isFavorite()).isTrue();

        // Toggle back off (unfavorite from library or Favorites view).
        mockMvc.perform(patch("/api/books/{id}/favorite", bookId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.favorite").value(false));
        assertThat(bookRepository.findById(bookId).orElseThrow().isFavorite()).isFalse();
    }

    @Test
    void listFavorites_returnsOnlyFavoriteBooks() throws Exception {
        long favId = uploadAndGetId(createPdfBytes("Pinned"), "pinned.pdf");
        uploadAndGetId(createPdfBytes("Plain"), "plain.pdf");
        mockMvc.perform(patch("/api/books/{id}/favorite", favId))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/books/favorites"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(favId))
                .andExpect(jsonPath("$[0].title").value("Pinned"))
                .andExpect(jsonPath("$[0].favorite").value(true));
    }

    @Test
    void toggleFavoriteForUnknownBookReturns404() throws Exception {
        mockMvc.perform(patch("/api/books/{id}/favorite", 999999L))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404));
    }

    // ------------------------------------------------------------------
    // Recent (last opened)
    // ------------------------------------------------------------------

    @Test
    void markOpened_setsTimestampAndRecentListIsMostRecentFirst() throws Exception {
        long olderId = uploadAndGetId(createPdfBytes("Older Open"), "older.pdf");
        long newerId = uploadAndGetId(createPdfBytes("Newer Open"), "newer.pdf");
        uploadAndGetId(createPdfBytes("Never Opened"), "never.pdf");

        // Explicit timestamps keep the ordering assertion deterministic
        // (two endpoint calls could land in the same stored millisecond).
        var older = bookRepository.findById(olderId).orElseThrow();
        older.setLastOpenedAt(java.time.LocalDateTime.of(2026, 1, 1, 10, 0));
        bookRepository.save(older);
        var newer = bookRepository.findById(newerId).orElseThrow();
        newer.setLastOpenedAt(java.time.LocalDateTime.of(2026, 1, 2, 10, 0));
        bookRepository.save(newer);

        mockMvc.perform(get("/api/books/recent"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].id").value(newerId))
                .andExpect(jsonPath("$[1].id").value(olderId));

        // Opening the older book again moves it to the top of Recent.
        mockMvc.perform(post("/api/books/{id}/opened", olderId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lastOpenedAt").isNotEmpty());
        assertThat(bookRepository.findById(olderId).orElseThrow().getLastOpenedAt()).isNotNull();

        mockMvc.perform(get("/api/books/recent"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(olderId));
    }

    @Test
    void markOpenedForUnknownBookReturns404() throws Exception {
        mockMvc.perform(post("/api/books/{id}/opened", 999999L))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404));
    }

    @Test
    void deletedBookDisappearsFromFavoritesAndRecent() throws Exception {
        long bookId = uploadAndGetId(createPdfBytes("Short Lived"), "short-lived.pdf");
        mockMvc.perform(patch("/api/books/{id}/favorite", bookId))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/books/{id}/opened", bookId))
                .andExpect(status().isOk());

        mockMvc.perform(delete("/api/books/{id}", bookId))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/books/favorites"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
        mockMvc.perform(get("/api/books/recent"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private ResultActions upload(byte[] pdfBytes, String fileName) throws Exception {
        var filePart = new MockMultipartFile("file", fileName, "application/pdf", pdfBytes);
        return mockMvc.perform(multipart("/api/books").file(filePart));
    }

    /** Uploads a PDF and returns the new book's id. */
    private long uploadAndGetId(byte[] pdfBytes, String fileName) throws Exception {
        MvcResult result = upload(pdfBytes, fileName)
                .andExpect(status().isCreated())
                .andReturn();
        return extractId(result);
    }

    private long extractId(MvcResult result) throws Exception {
        String body = result.getResponse().getContentAsString();
        return new ObjectMapper().readTree(body).get("id").asLong();
    }

    /** Generates a minimal but real 1-page PDF with PDFBox. */
    private byte[] createPdfBytes(String title) throws IOException {
        try (PDDocument document = new PDDocument()) {
            document.addPage(new PDPage());
            document.getDocumentInformation().setTitle(title);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            document.save(out);
            return out.toByteArray();
        }
    }
}
