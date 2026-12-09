package at.fhtw.documentmanagementsystem.presentation;

import at.fhtw.documentmanagementsystem.business.DocumentSearchService;
import at.fhtw.documentmanagementsystem.business.DocumentService;
import at.fhtw.documentmanagementsystem.business.dto.DocumentDto;
import at.fhtw.documentmanagementsystem.business.dto.DocumentFileDto;
import at.fhtw.documentmanagementsystem.business.dto.DocumentUpdateDto;
import at.fhtw.documentmanagementsystem.business.dto.DocumentUploadDto;
import at.fhtw.documentmanagementsystem.business.dto.StatusChangeDto;
import at.fhtw.documentmanagementsystem.business.exception.DocumentLockedException;
import at.fhtw.documentmanagementsystem.business.exception.DocumentNotReadyException;
import at.fhtw.documentmanagementsystem.business.exception.InvalidDocumentException;
import at.fhtw.documentmanagementsystem.business.exception.InvalidSearchQueryException;
import at.fhtw.documentmanagementsystem.business.exception.InvalidStatusChangeException;
import at.fhtw.documentmanagementsystem.business.exception.ResourceNotFoundException;
import at.fhtw.documentmanagementsystem.messaging.MessagePublishException;
import at.fhtw.documentmanagementsystem.persistence.entity.DocumentStatus;
import at.fhtw.documentmanagementsystem.search.SearchException;
import at.fhtw.documentmanagementsystem.storage.StorageException;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.net.ConnectException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = DocumentController.class)
@Import(GlobalExceptionHandler.class)
class DocumentControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private DocumentService documentService;

    @MockitoBean
    private DocumentSearchService documentSearchService;

    @Test
    void search_returnsMatchingDocuments() throws Exception {
        when(documentSearchService.search("Hello")).thenReturn(List.of(document(1L, "HelloWorld.pdf")));

        mockMvc.perform(get("/api/documents/search").param("query", "Hello"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].title").value("HelloWorld.pdf"));
    }

    @Test
    void search_withoutQuery_returns400() throws Exception {
        mockMvc.perform(get("/api/documents/search"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void search_invalidQuery_returns400() throws Exception {
        when(documentSearchService.search(" "))
                .thenThrow(new InvalidSearchQueryException("Search query must not be blank or longer than 200 characters"));

        mockMvc.perform(get("/api/documents/search").param("query", " "))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(containsString("must not be blank")));
    }

    @Test
    void search_elasticsearchNotReachable_returns503() throws Exception {
        when(documentSearchService.search("Hello"))
                .thenThrow(new SearchException("Search in Elasticsearch failed", new ConnectException("Connection refused")));

        mockMvc.perform(get("/api/documents/search").param("query", "Hello"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.detail").value("Search is not available"));
    }

    @Test
    void upload_Returns503_WhenMessagePublishFails() throws Exception {
        MockMultipartFile file = new MockMultipartFile(
                "file", "test.pdf", "application/pdf", new byte[]{0x25, 0x50, 0x44, 0x46});

        when(documentService.upload(any()))
                .thenThrow(new MessagePublishException("RabbitMQ unreachable"));

        mockMvc.perform(multipart("/api/documents")
                        .file(file)
                        .param("title", "Test Title"))
                .andExpect(status().isServiceUnavailable());
    }

    @Test
    void upload_Returns503_WhenFileStorageFails() throws Exception {
        MockMultipartFile file = new MockMultipartFile(
                "file", "test.pdf", "application/pdf", new byte[]{0x25, 0x50, 0x44, 0x46});

        when(documentService.upload(any()))
                .thenThrow(new StorageException("Could not store file a.pdf", new UnknownHostException("rustfs")));

        mockMvc.perform(multipart("/api/documents").file(file))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.detail").value("File storage is not available"));
    }

    @Test
    void getAll_returnsDocuments() throws Exception {
        when(documentService.getAll()).thenReturn(List.of(document(1L, "Invoice")));

        mockMvc.perform(get("/api/documents"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(1))
                .andExpect(jsonPath("$[0].title").value("Invoice"));
    }

    @Test
    void getById_unknownId_returns404() throws Exception {
        when(documentService.getById(99L)).thenThrow(new ResourceNotFoundException("Document with id 99 not found"));

        mockMvc.perform(get("/api/documents/99"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.detail").value("Document with id 99 not found"));
    }

    @Test
    void getFile_returnsPdfInline() throws Exception {
        byte[] pdf = "%PDF-1.4 test".getBytes(StandardCharsets.UTF_8);
        when(documentService.getFile(1L)).thenReturn(new DocumentFileDto("Rechnung März.pdf", pdf));

        mockMvc.perform(get("/api/documents/1/file"))
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.APPLICATION_PDF))
                .andExpect(content().bytes(pdf))
                .andExpect(header().string("Content-Disposition", containsString("inline")))
                .andExpect(header().string("Content-Disposition", containsString("Rechnung")));
    }

    @Test
    void getFile_documentWithoutFile_returns404() throws Exception {
        when(documentService.getFile(1L)).thenThrow(new ResourceNotFoundException("Document with id 1 has no stored file"));

        mockMvc.perform(get("/api/documents/1/file"))
                .andExpect(status().isNotFound());
    }

    @Test
    void upload_validPdf_returns201WithLocation() throws Exception {
        MockMultipartFile file = new MockMultipartFile(
                "file",
                "invoice.pdf",
                "application/pdf",
                "%PDF-1.4 test".getBytes(StandardCharsets.UTF_8)
        );

        when(documentService.upload(any(DocumentUploadDto.class))).thenReturn(document(1L, "Invoice"));

        mockMvc.perform(multipart("/api/documents")
                        .file(file)
                        .param("title", "Invoice")
                        .param("changedBy", "Anna"))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", "/api/documents/1"))
                .andExpect(jsonPath("$.id").value(1));

        ArgumentCaptor<DocumentUploadDto> uploadDto = ArgumentCaptor.forClass(DocumentUploadDto.class);
        verify(documentService).upload(uploadDto.capture());
        assertThat(uploadDto.getValue().getChangedBy()).isEqualTo("Anna");
    }

    @Test
    void upload_withoutTitle_returns201() throws Exception {
        MockMultipartFile file = new MockMultipartFile(
                "file", "invoice.pdf", "application/pdf", "%PDF-1.4 test".getBytes(StandardCharsets.UTF_8));

        when(documentService.upload(any(DocumentUploadDto.class))).thenReturn(document(1L, "invoice.pdf"));

        mockMvc.perform(multipart("/api/documents").file(file))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.title").value("invoice.pdf"));
    }

    @Test
    void upload_invalidDocument_returns400() throws Exception {
        MockMultipartFile file = new MockMultipartFile(
                "file",
                "invoice.txt",
                "text/plain",
                "invalid".getBytes(StandardCharsets.UTF_8)
        );

        when(documentService.upload(any(DocumentUploadDto.class)))
                .thenThrow(new InvalidDocumentException("File must have a .pdf extension"));

        mockMvc.perform(multipart("/api/documents")
                        .file(file)
                        .param("title", "Invoice"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(containsString(".pdf extension")));
    }

    @Test
    void update_validTitle_returnsUpdatedDocument() throws Exception {
        when(documentService.update(eq(1L), any(DocumentUpdateDto.class)))
                .thenReturn(document(1L, "Updated Invoice"));

        mockMvc.perform(put("/api/documents/1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"title": "Updated Invoice"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value("Updated Invoice"));
    }

    @Test
    void update_blankTitle_returns400() throws Exception {
        mockMvc.perform(put("/api/documents/1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"title": ""}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(containsString("title")));
    }

    @Test
    void update_emptySummary_returns400() throws Exception {
        mockMvc.perform(put("/api/documents/1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"title": "Invoice", "summary": ""}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(containsString("summary")));
    }

    @Test
    void update_processingDocument_returns409() throws Exception {
        when(documentService.update(eq(1L), any(DocumentUpdateDto.class)))
                .thenThrow(new DocumentLockedException("Documents cannot be changed while they are being processed"));

        mockMvc.perform(put("/api/documents/1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"title": "Invoice", "content": "Hello World"}
                                """))
                .andExpect(status().isConflict());
    }

    @Test
    void delete_existingId_returns204() throws Exception {
        mockMvc.perform(delete("/api/documents/1"))
                .andExpect(status().isNoContent());

        verify(documentService).delete(1L);
    }

    @Test
    void delete_documentInReview_returns409() throws Exception {
        doThrow(new DocumentLockedException("Only received or rejected documents can be deleted"))
                .when(documentService).delete(1L);

        mockMvc.perform(delete("/api/documents/1"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("Only received or rejected documents can be deleted"));
    }

    @Test
    void changeStatus_allowedChange_returnsDocumentWithNewStatus() throws Exception {
        DocumentDto updated = DocumentDto.builder().id(1L).title("Invoice").status(DocumentStatus.IN_REVIEW).build();
        when(documentService.changeStatus(eq(1L), any(StatusChangeDto.class))).thenReturn(updated);

        mockMvc.perform(patch("/api/documents/1/status")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"status": "IN_REVIEW", "comment": "Review started"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("IN_REVIEW"));
    }

    @Test
    void changeStatus_notAllowedChange_returns409() throws Exception {
        when(documentService.changeStatus(eq(1L), any(StatusChangeDto.class)))
                .thenThrow(new InvalidStatusChangeException("Status change from RECEIVED to DONE is not allowed"));

        mockMvc.perform(patch("/api/documents/1/status")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"status": "DONE"}
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("Status change from RECEIVED to DONE is not allowed"));
    }

    @Test
    void retrySummary_returns202WithDocument() throws Exception {
        when(documentService.retrySummary(1L)).thenReturn(document(1L, "Invoice"));

        mockMvc.perform(post("/api/documents/1/summary"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.id").value(1))
                .andExpect(jsonPath("$.summary").doesNotExist());
    }

    @Test
    void retrySummary_ocrNotFinished_returns409() throws Exception {
        when(documentService.retrySummary(1L))
                .thenThrow(new DocumentNotReadyException("Text recognition for document 1 is not finished yet"));

        mockMvc.perform(post("/api/documents/1/summary"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("Text recognition for document 1 is not finished yet"));
    }

    @Test
    void getAll_dataAccessException_returns500() throws Exception {
        when(documentService.getAll()).thenThrow(new DataIntegrityViolationException("Database error"));

        mockMvc.perform(get("/api/documents"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.detail").value("A database error occurred"));
    }

    @Test
    void getAll_unexpectedException_returns500() throws Exception {
        when(documentService.getAll()).thenThrow(new RuntimeException("Unexpected error"));

        mockMvc.perform(get("/api/documents"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.detail").value("An unexpected error occurred"));
    }

    private static DocumentDto document(Long id, String title) {
        return DocumentDto.builder().id(id).title(title).build();
    }
}