package at.fhtw.paperlessbatch.business;

import at.fhtw.paperlessbatch.config.BatchProperties;
import at.fhtw.paperlessbatch.persistence.DocumentAccessEntity;
import at.fhtw.paperlessbatch.persistence.DocumentAccessRepository;
import at.fhtw.paperlessbatch.xml.AccessLogParser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.CannotCreateTransactionException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AccessLogImportServiceTest {

    private static final String VALID_LOG = """
            <accessLog source="intranet" date="2026-12-01">
                <access documentId="1" count="12"/>
                <access documentId="2" count="3"/>
            </accessLog>
            """;

    @TempDir
    Path root;

    private final DocumentAccessRepository repository = mock(DocumentAccessRepository.class);
    private AccessLogImportService service;

    @BeforeEach
    void setUp() throws Exception {
        BatchProperties properties = new BatchProperties(
                root.resolve("input"), root.resolve("archive"), root.resolve("error"), "access-log-*.xml");
        Files.createDirectories(properties.inputDir());
        service = new AccessLogImportService(new AccessLogParser(), repository, properties);
    }

    @Test
    @SuppressWarnings("unchecked")
    void savesEntriesAndArchivesFile() throws IOException {
        write("access-log-2026-12-01.xml", VALID_LOG);

        service.importAll();

        ArgumentCaptor<List<DocumentAccessEntity>> captor = ArgumentCaptor.forClass(List.class);
        verify(repository).saveAll(captor.capture());
        assertThat(captor.getValue()).hasSize(2);
        DocumentAccessEntity first = captor.getValue().getFirst();
        assertThat(first.getDocumentId()).isEqualTo(1L);
        assertThat(first.getAccessCount()).isEqualTo(12);
        assertThat(first.getAccessDate()).isEqualTo(LocalDate.of(2026, 12, 1));
        assertThat(first.getSourceSystem()).isEqualTo("intranet");
        assertThat(first.getFileName()).isEqualTo("access-log-2026-12-01.xml");
        assertThat(filesIn("input")).isEmpty();
        assertThat(filesIn("archive")).singleElement().asString().endsWith("_access-log-2026-12-01.xml");
    }

    @Test
    void movesInvalidFileToErrorFolder() throws IOException {
        write("access-log-broken.xml", "<accessLog/>");

        service.importAll();

        verify(repository, never()).saveAll(any());
        assertThat(filesIn("error")).singleElement().asString().endsWith("_access-log-broken.xml");
    }

    @Test
    void movesAlreadyImportedFileToErrorFolder() throws IOException {
        write("access-log-2026-12-01.xml", VALID_LOG);
        when(repository.saveAll(any())).thenThrow(new DataIntegrityViolationException("duplicate key"));

        service.importAll();

        assertThat(filesIn("error")).hasSize(1);
        assertThat(filesIn("archive")).isEmpty();
    }

    @Test
    void keepsFileWhenDatabaseIsNotAvailable() throws IOException {
        write("access-log-2026-12-01.xml", VALID_LOG);
        when(repository.saveAll(any())).thenThrow(new CannotCreateTransactionException("connection refused"));

        assertThatThrownBy(() -> service.importAll()).isInstanceOf(CannotCreateTransactionException.class);

        assertThat(filesIn("input")).containsExactly("access-log-2026-12-01.xml");
    }

    @Test
    void ignoresFilesNotMatchingThePattern() throws IOException {
        write("notes.txt", "hello");

        service.importAll();

        verify(repository, never()).saveAll(any());
        assertThat(filesIn("input")).containsExactly("notes.txt");
    }

    private void write(String fileName, String content) throws IOException {
        Files.writeString(root.resolve("input").resolve(fileName), content);
    }

    private List<String> filesIn(String folder) throws IOException {
        Path path = root.resolve(folder);
        if (!Files.exists(path)) {
            return List.of();
        }
        try (Stream<Path> files = Files.list(path)) {
            return files.map(file -> file.getFileName().toString()).toList();
        }
    }
}
