package at.fhtw.paperlessbatch;

import at.fhtw.paperlessbatch.business.AccessLogImportService;
import at.fhtw.paperlessbatch.persistence.DocumentAccessEntity;
import at.fhtw.paperlessbatch.persistence.DocumentAccessRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

@SpringBootTest(properties = "batch.cron=-")
@Testcontainers(disabledWithoutDocker = true)
class AccessLogImportIntegrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:18-alpine");

    @TempDir
    static Path root;

    @DynamicPropertySource
    static void folders(DynamicPropertyRegistry registry) {
        registry.add("batch.input-dir", () -> root.resolve("input"));
        registry.add("batch.archive-dir", () -> root.resolve("archive"));
        registry.add("batch.error-dir", () -> root.resolve("error"));
    }

    @Autowired
    private AccessLogImportService importService;

    @Autowired
    private DocumentAccessRepository repository;

    @Test
    void importsSampleFileIntoPostgres() throws IOException {
        Files.createDirectories(root.resolve("input"));
        Files.copy(Path.of("samples/access-log-2026-12-01.xml"), root.resolve("input/access-log-2026-12-01.xml"));

        importService.importAll();

        assertThat(repository.findAll())
                .extracting(DocumentAccessEntity::getDocumentId, DocumentAccessEntity::getAccessCount,
                        DocumentAccessEntity::getAccessDate, DocumentAccessEntity::getSourceSystem)
                .containsExactlyInAnyOrder(
                        tuple(1L, 12, LocalDate.of(2026, 12, 1), "intranet"),
                        tuple(2L, 3, LocalDate.of(2026, 12, 1), "intranet"),
                        tuple(3L, 7, LocalDate.of(2026, 12, 1), "intranet"));
        assertThat(root.resolve("input")).isEmptyDirectory();
    }
}
