package com.bookflow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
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

import com.bookflow.repository.BookRepository;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Reading-progress tests: saving the last-read page, restoring it,
 * calculating the progress fraction, persistence in SQLite, the
 * Continue Reading list (ordering + exclusions), and safe handling of
 * invalid/deleted books. Runs against a throwaway database and storage
 * folder under {@code target/}, like {@link BookApiIntegrationTest}.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:sqlite:./target/bookflow-test.db",
        "bookflow.storage.path=./target/test-pdfs",
        "bookflow.covers.path=./target/test-covers",
        "spring.jpa.show-sql=false",
        "server.port=0"
})
@AutoConfigureMockMvc
class ReadingProgressIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private BookRepository bookRepository;

    @Value("${bookflow.storage.path}")
    private String storagePath;

    @Value("${bookflow.covers.path}")
    private String coversPath;

    @BeforeEach
    void cleanState() throws IOException {
        bookRepository.deleteAll();
        cleanDirectory(Path.of(storagePath));
        cleanDirectory(Path.of(coversPath));
    }

    private void cleanDirectory(Path directory) throws IOException {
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
    }

    // ------------------------------------------------------------------
    // Saving / restoring / calculating progress
    // ------------------------------------------------------------------

    @Test
    void newBookHasNoProgress() throws Exception {
        long bookId = uploadAndGetId(createPdfBytes("Fresh Pages", 10), "fresh.pdf");

        mockMvc.perform(get("/api/books/{id}", bookId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.readingProgress").value(0.0))
                .andExpect(jsonPath("$.lastReadPage").doesNotExist());

        var saved = bookRepository.findById(bookId).orElseThrow();
        assertThat(saved.getLastReadPage()).isNull();
        assertThat(saved.getLastReadAt()).isNull();
        assertThat(saved.readingProgress()).isEqualTo(0.0);
    }

    @Test
    void saveProgress_persistsPageAndFractionAndRestoresOnGet() throws Exception {
        long bookId = uploadAndGetId(createPdfBytes("Progress Book", 10), "progress.pdf");

        // Page 5 of 10 -> 50%
        mockMvc.perform(put("/api/books/{id}/progress", bookId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"pageNumber\":5}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lastReadPage").value(5))
                .andExpect(jsonPath("$.readingProgress").value(0.5))
                .andExpect(jsonPath("$.lastReadAt").isNotEmpty());

        // Persisted in SQLite (what survives an application restart).
        var saved = bookRepository.findById(bookId).orElseThrow();
        assertThat(saved.getLastReadPage()).isEqualTo(5);
        assertThat(saved.getLastReadAt()).isNotNull();
        assertThat(saved.readingProgress()).isCloseTo(0.5, within(1e-9));

        // Restoring = reading the book back gives the same saved page.
        mockMvc.perform(get("/api/books/{id}", bookId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lastReadPage").value(5))
                .andExpect(jsonPath("$.readingProgress").value(0.5))
                .andExpect(jsonPath("$.lastReadAt").isNotEmpty());

        // And progress keeps updating as the reader moves on.
        mockMvc.perform(put("/api/books/{id}/progress", bookId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"pageNumber\":8}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lastReadPage").value(8))
                .andExpect(jsonPath("$.readingProgress").value(0.8));
        assertThat(bookRepository.findById(bookId).orElseThrow().getLastReadPage()).isEqualTo(8);
    }

    @Test
    void lastPageIsComplete() throws Exception {
        long bookId = uploadAndGetId(createPdfBytes("Finish Me", 4), "finish.pdf");

        mockMvc.perform(put("/api/books/{id}/progress", bookId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"pageNumber\":4}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.readingProgress").value(1.0));

        assertThat(bookRepository.findById(bookId).orElseThrow().isCompleted()).isTrue();
    }

    // ------------------------------------------------------------------
    // Continue Reading
    // ------------------------------------------------------------------

    @Test
    void continueReading_listsUnfinishedByMostRecentlyRead() throws Exception {
        long olderId = uploadAndGetId(createPdfBytes("Older Continue", 10), "older.pdf");
        long newerId = uploadAndGetId(createPdfBytes("Newer Continue", 10), "newer.pdf");
        long finishedId = uploadAndGetId(createPdfBytes("Already Finished", 10), "finished.pdf");
        long untouchedId = uploadAndGetId(createPdfBytes("Never Started", 10), "untouched.pdf");

        saveProgressViaApi(olderId, 3);
        saveProgressViaApi(newerId, 7);
        saveProgressViaApi(finishedId, 10);

        // Explicit timestamps keep the ordering assertion deterministic.
        setLastReadAt(olderId, LocalDateTime.of(2026, 1, 1, 10, 0));
        setLastReadAt(newerId, LocalDateTime.of(2026, 1, 2, 10, 0));

        mockMvc.perform(get("/api/books/continue-reading"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].id").value(newerId))
                .andExpect(jsonPath("$[0].lastReadPage").value(7))
                .andExpect(jsonPath("$[1].id").value(olderId));

        // Reading the older book again moves it back to the top.
        setLastReadAt(olderId, LocalDateTime.of(2026, 1, 3, 10, 0));
        mockMvc.perform(get("/api/books/continue-reading"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(olderId));

        assertThat(untouchedId).isNotEqualTo(finishedId); // both excluded above (length is 2)
    }

    // ------------------------------------------------------------------
    // Invalid input / invalid stored values / deleted books
    // ------------------------------------------------------------------

    @Test
    void invalidProgressPagesRejectedWith400() throws Exception {
        long bookId = uploadAndGetId(createPdfBytes("Short Book", 3), "short.pdf");

        for (String body : new String[] {"{\"pageNumber\":0}", "{\"pageNumber\":-1}",
                "{\"pageNumber\":4}", "{\"pageNumber\":99}", "{}"}) {
            mockMvc.perform(put("/api/books/{id}/progress", bookId)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.status").value(400));
        }
        assertThat(bookRepository.findById(bookId).orElseThrow().getLastReadPage()).isNull();
    }

    @Test
    void progressForUnknownBookReturns404() throws Exception {
        mockMvc.perform(put("/api/books/{id}/progress", 999999L)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"pageNumber\":1}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404));
    }

    @Test
    void invalidStoredPageIsHandledSafely() throws Exception {
        long bookId = uploadAndGetId(createPdfBytes("Stale Progress", 10), "stale.pdf");

        // Simulate a stale/corrupt saved page beyond the document's end.
        var saved = bookRepository.findById(bookId).orElseThrow();
        saved.setLastReadPage(999);
        saved.setLastReadAt(LocalDateTime.of(2026, 1, 1, 10, 0));
        bookRepository.save(saved);

        mockMvc.perform(get("/api/books/{id}", bookId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lastReadPage").value(10))
                .andExpect(jsonPath("$.readingProgress").value(1.0));

        // Treated as completed -> excluded from Continue Reading.
        mockMvc.perform(get("/api/books/continue-reading"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));

        // A non-positive stored page reads back as "not started".
        saved = bookRepository.findById(bookId).orElseThrow();
        saved.setLastReadPage(0);
        bookRepository.save(saved);
        mockMvc.perform(get("/api/books/{id}", bookId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.readingProgress").value(0.0));
    }

    @Test
    void deletedBookLosesItsProgress() throws Exception {
        long bookId = uploadAndGetId(createPdfBytes("Doomed Progress", 6), "doomed.pdf");
        saveProgressViaApi(bookId, 3);

        mockMvc.perform(delete("/api/books/{id}", bookId))
                .andExpect(status().isNoContent());

        assertThat(bookRepository.findById(bookId)).isEmpty();
        mockMvc.perform(get("/api/books/{id}", bookId))
                .andExpect(status().isNotFound());
        mockMvc.perform(put("/api/books/{id}/progress", bookId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"pageNumber\":2}"))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/books/continue-reading"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private void saveProgressViaApi(long bookId, int pageNumber) throws Exception {
        mockMvc.perform(put("/api/books/{id}/progress", bookId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"pageNumber\":" + pageNumber + "}"))
                .andExpect(status().isOk());
    }

    private void setLastReadAt(long bookId, LocalDateTime when) {
        var book = bookRepository.findById(bookId).orElseThrow();
        book.setLastReadAt(when);
        bookRepository.save(book);
    }

    private long uploadAndGetId(byte[] pdfBytes, String fileName) throws Exception {
        var filePart = new MockMultipartFile("file", fileName, "application/pdf", pdfBytes);
        MvcResult result = mockMvc.perform(multipart("/api/books").file(filePart))
                .andExpect(status().isCreated())
                .andReturn();
        String body = result.getResponse().getContentAsString();
        return new ObjectMapper().readTree(body).get("id").asLong();
    }

    /** Generates a minimal but real PDF with the given number of pages. */
    private byte[] createPdfBytes(String title, int pages) throws IOException {
        try (PDDocument document = new PDDocument()) {
            for (int i = 0; i < pages; i++) {
                document.addPage(new PDPage());
            }
            document.getDocumentInformation().setTitle(title);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            document.save(out);
            return out.toByteArray();
        }
    }
}
