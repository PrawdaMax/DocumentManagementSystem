package at.fhtw.documentmanagementsystem.integration;

import at.fhtw.documentmanagementsystem.business.dto.DocumentDto;
import at.fhtw.documentmanagementsystem.business.dto.DocumentHistoryDto;
import at.fhtw.documentmanagementsystem.business.dto.DocumentUpdateDto;
import at.fhtw.documentmanagementsystem.business.dto.StatusChangeDto;
import at.fhtw.documentmanagementsystem.persistence.entity.DocumentStatus;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.List;

import static at.fhtw.documentmanagementsystem.persistence.entity.DocumentStatus.IN_REVIEW;
import static at.fhtw.documentmanagementsystem.persistence.entity.DocumentStatus.PROCESSING;
import static at.fhtw.documentmanagementsystem.persistence.entity.DocumentStatus.REJECTED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

class DocumentWorkflowIT {

    private static final String BASE_URL = System.getProperty("it.baseUrl", "http://localhost");
    private static final Duration TIMEOUT = Duration.ofMinutes(5);

    private static final RestClient client = RestClient.create(BASE_URL + "/api/documents");

    @BeforeAll
    static void waitUntilServerIsUp() {
        await().atMost(TIMEOUT).ignoreExceptions()
                .until(() -> client.get().retrieve().toBodilessEntity().getStatusCode().is2xxSuccessful());
    }

    @Test
    void uploadedDocumentIsProcessedSearchableReviewedAndDeleted() {
        DocumentDto uploaded = upload("HelloWorld.pdf", "Integration Test");
        Long id = uploaded.getId();
        assertThat(uploaded.getStatus()).isEqualTo(PROCESSING);

        DocumentDto processed = await().atMost(TIMEOUT)
                .until(() -> get(id), document -> document.getStatus() == IN_REVIEW);
        assertThat(processed.getContent()).containsIgnoringCase("Hello World");
        assertThat(processed.getSummary() != null || processed.getSummaryError() != null).isTrue();

        await().atMost(TIMEOUT).until(() -> searchIds("Hello"), ids -> ids.contains(id));

        update(id, "Integration Test renamed");
        assertThat(get(id).getTitle()).isEqualTo("Integration Test renamed");

        changeStatus(id, REJECTED, "Rejected by the integration test");
        assertThat(history(id)).extracting(DocumentHistoryDto::getComment)
                .contains("Document uploaded", "OCR completed", "Rejected by the integration test");

        client.delete().uri("/{id}", id).retrieve().toBodilessEntity();
        assertThatThrownBy(() -> get(id)).isInstanceOf(HttpClientErrorException.NotFound.class);
    }

    private DocumentDto upload(String fileName, String title) {
        LinkedMultiValueMap<String, Object> form = new LinkedMultiValueMap<>();
        form.add("file", new ClassPathResource(fileName));
        form.add("title", title);
        form.add("changedBy", "Integration Test");
        return client.post().contentType(MediaType.MULTIPART_FORM_DATA).body(form).retrieve().body(DocumentDto.class);
    }

    private DocumentDto get(Long id) {
        return client.get().uri("/{id}", id).retrieve().body(DocumentDto.class);
    }

    private List<Long> searchIds(String query) {
        List<DocumentDto> hits = client.get().uri("/search?query={query}", query).retrieve()
                .body(new ParameterizedTypeReference<>() {});
        return hits.stream().map(DocumentDto::getId).toList();
    }

    private void update(Long id, String title) {
        client.put().uri("/{id}", id).contentType(MediaType.APPLICATION_JSON)
                .body(DocumentUpdateDto.builder().title(title).build()).retrieve().toBodilessEntity();
    }

    private void changeStatus(Long id, DocumentStatus status, String comment) {
        client.patch().uri("/{id}/status", id).contentType(MediaType.APPLICATION_JSON)
                .body(StatusChangeDto.builder().status(status).comment(comment).changedBy("Integration Test").build())
                .retrieve().toBodilessEntity();
    }

    private List<DocumentHistoryDto> history(Long id) {
        return client.get().uri("/{id}/history", id).retrieve().body(new ParameterizedTypeReference<>() {});
    }
}
