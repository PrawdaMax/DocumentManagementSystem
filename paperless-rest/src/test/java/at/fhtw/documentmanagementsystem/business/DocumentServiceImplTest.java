package at.fhtw.documentmanagementsystem.business;

import at.fhtw.documentmanagementsystem.business.dto.DocumentDto;
import at.fhtw.documentmanagementsystem.business.dto.DocumentFileDto;
import at.fhtw.documentmanagementsystem.business.dto.DocumentHistoryDto;
import at.fhtw.documentmanagementsystem.business.dto.DocumentUpdateDto;
import at.fhtw.documentmanagementsystem.business.dto.DocumentUploadDto;
import at.fhtw.documentmanagementsystem.business.dto.StatusChangeDto;
import at.fhtw.documentmanagementsystem.business.exception.DocumentLockedException;
import at.fhtw.documentmanagementsystem.business.exception.DocumentNotReadyException;
import at.fhtw.documentmanagementsystem.business.exception.InvalidDocumentException;
import at.fhtw.documentmanagementsystem.business.exception.InvalidStatusChangeException;
import at.fhtw.documentmanagementsystem.business.exception.ResourceNotFoundException;
import at.fhtw.documentmanagementsystem.business.mapper.DocumentHistoryMapper;
import at.fhtw.documentmanagementsystem.business.mapper.DocumentMapper;
import at.fhtw.documentmanagementsystem.business.validation.DocumentUploadValidator;
import at.fhtw.documentmanagementsystem.messaging.GenAiMessage;
import at.fhtw.documentmanagementsystem.messaging.IndexMessage;
import at.fhtw.documentmanagementsystem.messaging.MessagePublishException;
import at.fhtw.documentmanagementsystem.messaging.MessagePublisher;
import at.fhtw.documentmanagementsystem.messaging.OcrMessage;
import at.fhtw.documentmanagementsystem.persistence.entity.DocumentEntity;
import at.fhtw.documentmanagementsystem.persistence.entity.DocumentHistoryEntity;
import at.fhtw.documentmanagementsystem.persistence.repository.DocumentRepository;
import at.fhtw.documentmanagementsystem.search.SearchIndex;
import at.fhtw.documentmanagementsystem.storage.FileStorage;
import at.fhtw.documentmanagementsystem.storage.StorageException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mapstruct.factory.Mappers;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static at.fhtw.documentmanagementsystem.persistence.entity.DocumentStatus.ARCHIVED;
import static at.fhtw.documentmanagementsystem.persistence.entity.DocumentStatus.DONE;
import static at.fhtw.documentmanagementsystem.persistence.entity.DocumentStatus.IN_REVIEW;
import static at.fhtw.documentmanagementsystem.persistence.entity.DocumentStatus.PROCESSING;
import static at.fhtw.documentmanagementsystem.persistence.entity.DocumentStatus.RECEIVED;
import static at.fhtw.documentmanagementsystem.persistence.entity.DocumentStatus.REJECTED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DocumentServiceImplTest {

    @Mock
    private DocumentRepository documentRepository;

    @Spy
    private DocumentMapper documentMapper = Mappers.getMapper(DocumentMapper.class);

    @Spy
    private DocumentHistoryMapper documentHistoryMapper = Mappers.getMapper(DocumentHistoryMapper.class);

    @Mock
    private DocumentUploadValidator documentUploadValidator;

    @Mock
    private MessagePublisher messagePublisher;

    @Mock
    private FileStorage fileStorage;

    @Mock
    private SearchIndex searchIndex;

    @InjectMocks
    private DocumentServiceImpl documentService;

    @Test
    void upload_Success_StoresFileAndPublishesOcrMessageWithSameKey() {
        DocumentUploadDto uploadDto = DocumentUploadDto.builder()
                .title("Rechnung")
                .fileName("rechnung.pdf")
                .fileContent(new byte[]{0x25, 0x50, 0x44, 0x46})
                .build();

        DocumentEntity entity = document(10L, "Rechnung");
        entity.setFileName("rechnung.pdf");

        when(documentRepository.save(any(DocumentEntity.class))).thenReturn(entity);

        DocumentDto result = documentService.upload(uploadDto);

        assertThat(result).isNotNull();
        assertThat(result.getId()).isEqualTo(10L);
        verify(documentUploadValidator).validate(uploadDto);
        ArgumentCaptor<String> objectKey = ArgumentCaptor.forClass(String.class);
        verify(fileStorage).store(objectKey.capture(), eq(uploadDto.getFileContent()));
        assertThat(objectKey.getValue()).endsWith(".pdf");
        verify(messagePublisher).sendOcrMessage(new OcrMessage(10L, "rechnung.pdf", objectKey.getValue()));
    }

    @Test
    void upload_publishFails_deletesStoredFileAndRethrows() {
        when(documentRepository.save(any(DocumentEntity.class))).thenAnswer(invocation -> invocation.getArgument(0));
        doThrow(new MessagePublishException("RabbitMQ unreachable")).when(messagePublisher).sendOcrMessage(any());

        assertThatThrownBy(() -> documentService.upload(pdfUpload()))
                .isInstanceOf(MessagePublishException.class);

        ArgumentCaptor<String> objectKey = ArgumentCaptor.forClass(String.class);
        verify(fileStorage).store(objectKey.capture(), any());
        verify(fileStorage).delete(objectKey.getValue());
    }

    @Test
    void upload_storageNotReachable_savesNothingAndSendsNothing() {
        doThrow(new StorageException("Could not store file", new UnknownHostException("rustfs")))
                .when(fileStorage).store(any(), any());

        assertThatThrownBy(() -> documentService.upload(pdfUpload()))
                .isInstanceOf(StorageException.class);

        verifyNoInteractions(documentRepository, messagePublisher);
    }

    @Test
    void getById_existingId_returnsDocument() {
        when(documentRepository.findById(1L)).thenReturn(Optional.of(document(1L, "Invoice")));

        DocumentDto result = documentService.getById(1L);

        assertThat(result.getId()).isEqualTo(1L);
        assertThat(result.getTitle()).isEqualTo("Invoice");
    }

    @Test
    void getById_unknownId_throwsResourceNotFoundException() {
        when(documentRepository.findById(99L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> documentService.getById(99L))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessageContaining("99");
    }

    @Test
    void getFile_documentWithFile_returnsFileNameAndContent() {
        DocumentEntity existing = document(1L, "Invoice");
        existing.setFileName("invoice.pdf");
        existing.setObjectKey("a.pdf");
        when(documentRepository.findById(1L)).thenReturn(Optional.of(existing));
        when(fileStorage.load("a.pdf")).thenReturn(new byte[]{1, 2, 3});

        DocumentFileDto file = documentService.getFile(1L);

        assertThat(file.fileName()).isEqualTo("invoice.pdf");
        assertThat(file.content()).containsExactly(1, 2, 3);
    }

    @Test
    void getFile_documentWithoutFile_throwsResourceNotFoundException() {
        when(documentRepository.findById(1L)).thenReturn(Optional.of(document(1L, "Uploaded in Sprint 3")));

        assertThatThrownBy(() -> documentService.getFile(1L))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessageContaining("no stored file");
        verifyNoInteractions(fileStorage);
    }

    @Test
    void upload_validPdf_savesNewDocumentAndStartsProcessing() {
        DocumentUploadDto uploadDto = DocumentUploadDto.builder()
                .title("Invoice")
                .fileName("invoice.pdf")
                .fileContent("%PDF-1.4 content".getBytes(StandardCharsets.UTF_8))
                .changedBy(" Anna ")
                .build();

        when(documentRepository.save(any(DocumentEntity.class))).thenAnswer(invocation -> {
            DocumentEntity entity = invocation.getArgument(0);
            entity.setId(1L);
            return entity;
        });

        DocumentDto result = documentService.upload(uploadDto);

        ArgumentCaptor<DocumentEntity> captor = ArgumentCaptor.forClass(DocumentEntity.class);
        verify(documentRepository).save(captor.capture());
        DocumentEntity saved = captor.getValue();

        assertThat(saved.getTitle()).isEqualTo("Invoice");
        assertThat(saved.getFileName()).isEqualTo("invoice.pdf");
        assertThat(saved.getContentType()).isEqualTo("application/pdf");
        assertThat(saved.getStatus()).isEqualTo(PROCESSING);
        assertThat(saved.getHistory()).extracting(DocumentHistoryEntity::getStatus).containsExactly(RECEIVED, PROCESSING);
        assertThat(saved.getHistory()).extracting(DocumentHistoryEntity::getChangedBy).containsExactly("Anna", null);
        assertThat(result.getId()).isEqualTo(1L);

        ArgumentCaptor<String> objectKey = ArgumentCaptor.forClass(String.class);
        verify(fileStorage).store(objectKey.capture(), any());
        assertThat(saved.getObjectKey()).isEqualTo(objectKey.getValue());
    }

    @Test
    void upload_invalidFile_throwsInvalidDocumentExceptionAndStoresNothing() {
        DocumentUploadDto uploadDto = DocumentUploadDto.builder()
                .title("Invoice")
                .fileName("invoice.txt")
                .fileContent("invalid".getBytes(StandardCharsets.UTF_8))
                .build();

        doThrow(new InvalidDocumentException("File must have a .pdf extension"))
                .when(documentUploadValidator).validate(uploadDto);

        assertThatThrownBy(() -> documentService.upload(uploadDto))
                .isInstanceOf(InvalidDocumentException.class);
        verifyNoInteractions(fileStorage, documentRepository, messagePublisher);
    }

    @Test
    void update_existingId_updatesTitle() {
        DocumentEntity existing = document(1L, "Old title");
        DocumentUpdateDto updateDto = DocumentUpdateDto.builder().title("New title").build();

        when(documentRepository.findById(1L)).thenReturn(Optional.of(existing));
        when(documentRepository.save(existing)).thenReturn(existing);

        DocumentDto result = documentService.update(1L, updateDto);

        assertThat(result.getTitle()).isEqualTo("New title");
        verifyNoInteractions(messagePublisher);
    }

    @Test
    void update_archivedDocument_throwsDocumentLockedException() {
        DocumentEntity existing = document(1L, "Old title");
        existing.setStatus(ARCHIVED);
        when(documentRepository.findById(1L)).thenReturn(Optional.of(existing));

        assertThatThrownBy(() -> documentService.update(1L, DocumentUpdateDto.builder().title("New title").build()))
                .isInstanceOf(DocumentLockedException.class);
        assertThat(existing.getTitle()).isEqualTo("Old title");
        verify(documentRepository, never()).save(any());
    }

    @Test
    void update_documentWithText_sendsIndexMessageWithNewTitle() {
        DocumentEntity existing = document(1L, "Old title");
        existing.setContent("Hello World");
        when(documentRepository.findById(1L)).thenReturn(Optional.of(existing));
        when(documentRepository.save(existing)).thenReturn(existing);

        documentService.update(1L, DocumentUpdateDto.builder().title("New title").build());

        verify(messagePublisher).sendIndexMessage(new IndexMessage(1L, "New title", "Hello World"));
    }

    @Test
    void update_summaryAndText_savesBothClearsSummaryErrorAndReindexes() {
        DocumentEntity existing = document(1L, "Invoice");
        existing.setStatus(IN_REVIEW);
        existing.setContent("Helo Wrld");
        existing.setSummaryError("Gemini error 429: Quota exceeded");
        when(documentRepository.findById(1L)).thenReturn(Optional.of(existing));
        when(documentRepository.save(existing)).thenReturn(existing);

        DocumentDto result = documentService.update(1L, DocumentUpdateDto.builder()
                .title("Invoice").summary("A short invoice.").content("Hello World").build());

        assertThat(result.getSummary()).isEqualTo("A short invoice.");
        assertThat(result.getSummaryError()).isNull();
        assertThat(result.getContent()).isEqualTo("Hello World");
        verify(messagePublisher).sendIndexMessage(new IndexMessage(1L, "Invoice", "Hello World"));
    }

    @Test
    void update_textAfterFailedOcr_clearsOcrError() {
        DocumentEntity existing = document(1L, "Invoice");
        existing.setStatus(IN_REVIEW);
        existing.setOcrError("PDFPageCountError: Unable to get page count");
        when(documentRepository.findById(1L)).thenReturn(Optional.of(existing));
        when(documentRepository.save(existing)).thenReturn(existing);

        DocumentDto result = documentService.update(1L, DocumentUpdateDto.builder()
                .title("Invoice").content("Typed by hand").build());

        assertThat(result.getContent()).isEqualTo("Typed by hand");
        assertThat(result.getOcrError()).isNull();
    }

    @Test
    void update_onlyTitle_keepsSummaryAndText() {
        DocumentEntity existing = document(1L, "Old title");
        existing.setContent("Hello World");
        existing.setSummary("A short text.");
        when(documentRepository.findById(1L)).thenReturn(Optional.of(existing));
        when(documentRepository.save(existing)).thenReturn(existing);

        DocumentDto result = documentService.update(1L, DocumentUpdateDto.builder().title("New title").build());

        assertThat(result.getSummary()).isEqualTo("A short text.");
        assertThat(result.getContent()).isEqualTo("Hello World");
    }

    @Test
    void update_processingDocument_throwsDocumentLockedException() {
        DocumentEntity existing = document(1L, "Old title");
        existing.setStatus(PROCESSING);
        when(documentRepository.findById(1L)).thenReturn(Optional.of(existing));

        assertThatThrownBy(() -> documentService.update(1L, DocumentUpdateDto.builder().title("New title").build()))
                .isInstanceOf(DocumentLockedException.class);
        verify(documentRepository, never()).save(any());
    }

    @Test
    void saveOcrResult_processingDocument_savesTextKeepsProcessingAndSendsMessages() {
        DocumentEntity existing = document(1L, "Invoice");
        existing.setStatus(PROCESSING);
        when(documentRepository.findById(1L)).thenReturn(Optional.of(existing));

        documentService.saveOcrResult(1L, "Hello World", null);

        verify(documentRepository).save(existing);
        assertThat(existing.getContent()).isEqualTo("Hello World");
        assertThat(existing.getStatus()).isEqualTo(PROCESSING);
        assertThat(existing.getHistory()).extracting(DocumentHistoryEntity::getComment).containsExactly("OCR completed");
        assertThat(existing.getHistory()).extracting(DocumentHistoryEntity::getChangedBy).containsOnlyNulls();
        verify(messagePublisher).sendIndexMessage(new IndexMessage(1L, "Invoice", "Hello World"));
        verify(messagePublisher).sendGenAiMessage(new GenAiMessage(1L, "Hello World"));
    }

    @Test
    void saveOcrResult_rejectedDocument_keepsStatus() {
        DocumentEntity existing = document(1L, "Invoice");
        existing.setStatus(REJECTED);
        when(documentRepository.findById(1L)).thenReturn(Optional.of(existing));

        documentService.saveOcrResult(1L, "Hello World", null);

        assertThat(existing.getStatus()).isEqualTo(REJECTED);
        assertThat(existing.getHistory()).extracting(DocumentHistoryEntity::getComment).containsExactly("OCR completed");
    }

    @Test
    void saveOcrResult_deletedDocument_savesNothingAndSendsNothing() {
        when(documentRepository.findById(99L)).thenReturn(Optional.empty());

        documentService.saveOcrResult(99L, "Hello World", null);

        verify(documentRepository, never()).save(any());
        verifyNoInteractions(messagePublisher);
    }

    @Test
    void saveOcrResult_noText_storesSummaryErrorAndMovesToInReview() {
        DocumentEntity existing = document(1L, "Invoice");
        existing.setStatus(PROCESSING);
        when(documentRepository.findById(1L)).thenReturn(Optional.of(existing));

        documentService.saveOcrResult(1L, "  ", null);

        verify(documentRepository).save(existing);
        assertThat(existing.getSummaryError()).isEqualTo("No text was found, so there is nothing to summarize");
        assertThat(existing.getStatus()).isEqualTo(IN_REVIEW);
        assertThat(existing.getHistory()).extracting(DocumentHistoryEntity::getComment)
                .containsExactly("OCR completed, no text found");
        verify(messagePublisher, never()).sendGenAiMessage(any());
    }

    @Test
    void saveSummaryResult_summary_storesSummaryAndMovesToInReview() {
        DocumentEntity existing = document(1L, "Invoice");
        existing.setStatus(PROCESSING);
        existing.setSummaryError("Gemini error 429: Quota exceeded");
        when(documentRepository.findById(1L)).thenReturn(Optional.of(existing));

        documentService.saveSummaryResult(1L, "A short summary.", null);

        verify(documentRepository).save(existing);
        assertThat(existing.getSummary()).isEqualTo("A short summary.");
        assertThat(existing.getSummaryError()).isNull();
        assertThat(existing.getStatus()).isEqualTo(IN_REVIEW);
        assertThat(existing.getHistory()).extracting(DocumentHistoryEntity::getComment).containsExactly("Summary generated");
    }

    @Test
    void saveSummaryResult_error_storesErrorAndMovesToInReview() {
        DocumentEntity existing = document(1L, "Invoice");
        existing.setStatus(PROCESSING);
        when(documentRepository.findById(1L)).thenReturn(Optional.of(existing));

        documentService.saveSummaryResult(1L, null, "Gemini error 429: Quota exceeded");

        verify(documentRepository).save(existing);
        assertThat(existing.getSummary()).isNull();
        assertThat(existing.getSummaryError()).isEqualTo("Gemini error 429: Quota exceeded");
        assertThat(existing.getStatus()).isEqualTo(IN_REVIEW);
        assertThat(existing.getHistory()).extracting(DocumentHistoryEntity::getComment).containsExactly("Summary failed");
    }

    @Test
    void saveSummaryResult_doneDocument_keepsStatus() {
        DocumentEntity existing = document(1L, "Invoice");
        existing.setStatus(DONE);
        when(documentRepository.findById(1L)).thenReturn(Optional.of(existing));

        documentService.saveSummaryResult(1L, "A short summary.", null);

        assertThat(existing.getStatus()).isEqualTo(DONE);
    }

    @Test
    void saveSummaryResult_deletedDocument_savesNothing() {
        when(documentRepository.findById(99L)).thenReturn(Optional.empty());

        documentService.saveSummaryResult(99L, "A short summary.", null);

        verify(documentRepository, never()).save(any());
    }

    @Test
    void retrySummary_withText_resetsSummaryAndSendsGenAiMessage() {
        DocumentEntity existing = document(1L, "Invoice");
        existing.setContent("Hello World");
        existing.setSummaryError("Gemini error 429: Quota exceeded");
        when(documentRepository.findById(1L)).thenReturn(Optional.of(existing));
        when(documentRepository.save(existing)).thenReturn(existing);

        DocumentDto result = documentService.retrySummary(1L);

        assertThat(result.getSummary()).isNull();
        assertThat(result.getSummaryError()).isNull();
        assertThat(existing.getHistory()).extracting(DocumentHistoryEntity::getComment).containsExactly("Summary restarted");
        verify(messagePublisher).sendGenAiMessage(new GenAiMessage(1L, "Hello World"));
    }

    @Test
    void retrySummary_archivedDocument_throwsDocumentLockedException() {
        DocumentEntity existing = document(1L, "Invoice");
        existing.setContent("Hello World");
        existing.setStatus(ARCHIVED);
        when(documentRepository.findById(1L)).thenReturn(Optional.of(existing));

        assertThatThrownBy(() -> documentService.retrySummary(1L))
                .isInstanceOf(DocumentLockedException.class);
        verifyNoInteractions(messagePublisher);
    }

    @Test
    void saveOcrResult_ocrFailed_storesErrorMovesToInReviewAndSendsNothing() {
        DocumentEntity existing = document(1L, "Invoice");
        existing.setStatus(PROCESSING);
        when(documentRepository.findById(1L)).thenReturn(Optional.of(existing));

        documentService.saveOcrResult(1L, null, "Unable to get page count");

        verify(documentRepository).save(existing);
        assertThat(existing.getContent()).isNull();
        assertThat(existing.getOcrError()).isEqualTo("Unable to get page count");
        assertThat(existing.getStatus()).isEqualTo(IN_REVIEW);
        assertThat(existing.getHistory()).extracting(DocumentHistoryEntity::getComment).containsExactly("OCR failed");
        verifyNoInteractions(messagePublisher);
    }

    @Test
    void saveOcrResult_ocrFailedWithoutMessage_storesDefaultError() {
        DocumentEntity existing = document(1L, "Invoice");
        existing.setStatus(PROCESSING);
        when(documentRepository.findById(1L)).thenReturn(Optional.of(existing));

        documentService.saveOcrResult(1L, null, null);

        assertThat(existing.getOcrError()).isEqualTo("Text recognition failed");
        assertThat(existing.getStatus()).isEqualTo(IN_REVIEW);
    }

    @Test
    void retrySummary_ocrFailed_throwsDocumentNotReadyException() {
        DocumentEntity existing = document(1L, "Invoice");
        existing.setOcrError("Unable to get page count");
        when(documentRepository.findById(1L)).thenReturn(Optional.of(existing));

        assertThatThrownBy(() -> documentService.retrySummary(1L))
                .isInstanceOf(DocumentNotReadyException.class)
                .hasMessageContaining("failed");

        verify(documentRepository, never()).save(any());
        verifyNoInteractions(messagePublisher);
    }

    @Test
    void retrySummary_ocrNotFinished_throwsDocumentNotReadyException() {
        when(documentRepository.findById(1L)).thenReturn(Optional.of(document(1L, "Invoice")));

        assertThatThrownBy(() -> documentService.retrySummary(1L))
                .isInstanceOf(DocumentNotReadyException.class);

        verify(documentRepository, never()).save(any());
        verifyNoInteractions(messagePublisher);
    }

    @Test
    void delete_existingId_deletesDocumentFileAndSearchEntry() {
        DocumentEntity existing = document(1L, "Invoice");
        existing.setObjectKey("a.pdf");
        when(documentRepository.findById(1L)).thenReturn(Optional.of(existing));

        documentService.delete(1L);

        verify(documentRepository).delete(existing);
        verify(fileStorage).delete("a.pdf");
        verify(searchIndex).delete(1L);
    }

    @Test
    void delete_documentInReview_throwsDocumentLockedException() {
        DocumentEntity existing = document(1L, "Invoice");
        existing.setStatus(IN_REVIEW);
        existing.setObjectKey("a.pdf");
        when(documentRepository.findById(1L)).thenReturn(Optional.of(existing));

        assertThatThrownBy(() -> documentService.delete(1L))
                .isInstanceOf(DocumentLockedException.class)
                .hasMessage("Only received or rejected documents can be deleted");
        verify(documentRepository, never()).delete(any());
        verifyNoInteractions(fileStorage, searchIndex);
    }

    @Test
    void delete_documentWithoutFile_deletesOnlyDocument() {
        DocumentEntity existing = document(1L, "Uploaded in Sprint 3");
        when(documentRepository.findById(1L)).thenReturn(Optional.of(existing));

        documentService.delete(1L);

        verify(documentRepository).delete(existing);
        verifyNoInteractions(fileStorage);
    }

    @Test
    void changeStatus_allowedChange_updatesStatusAndAddsHistoryEntry() {
        DocumentEntity existing = document(1L, "Invoice");
        when(documentRepository.findById(1L)).thenReturn(Optional.of(existing));
        when(documentRepository.save(existing)).thenReturn(existing);

        DocumentDto result = documentService.changeStatus(1L,
                StatusChangeDto.builder().status(IN_REVIEW).comment("Review started").changedBy("Anna").build());

        assertThat(result.getStatus()).isEqualTo(IN_REVIEW);
        assertThat(existing.getHistory()).hasSize(1);
        assertThat(existing.getHistory().getFirst().getStatus()).isEqualTo(IN_REVIEW);
        assertThat(existing.getHistory().getFirst().getComment()).isEqualTo("Review started");
        assertThat(existing.getHistory().getFirst().getChangedBy()).isEqualTo("Anna");
    }

    @Test
    void changeStatus_processingDocument_canOnlyBeRejected() {
        DocumentEntity existing = document(1L, "Invoice");
        existing.setStatus(PROCESSING);
        when(documentRepository.findById(1L)).thenReturn(Optional.of(existing));
        when(documentRepository.save(existing)).thenReturn(existing);

        assertThatThrownBy(() -> documentService.changeStatus(1L, StatusChangeDto.builder().status(IN_REVIEW).build()))
                .isInstanceOf(InvalidStatusChangeException.class);
        DocumentDto result = documentService.changeStatus(1L,
                StatusChangeDto.builder().status(REJECTED).comment("OCR is stuck").build());

        assertThat(result.getStatus()).isEqualTo(REJECTED);
    }

    @Test
    void changeStatus_rejectWithoutComment_throwsInvalidStatusChangeException() {
        DocumentEntity existing = document(1L, "Invoice");
        when(documentRepository.findById(1L)).thenReturn(Optional.of(existing));

        assertThatThrownBy(() -> documentService.changeStatus(1L,
                StatusChangeDto.builder().status(REJECTED).comment(" ").build()))
                .isInstanceOf(InvalidStatusChangeException.class)
                .hasMessage("Please enter a reason to reject the document");
        assertThat(existing.getStatus()).isEqualTo(RECEIVED);
        assertThat(existing.getHistory()).isEmpty();
    }

    @Test
    void changeStatus_notAllowedChange_throwsInvalidStatusChangeException() {
        DocumentEntity existing = document(1L, "Invoice");
        when(documentRepository.findById(1L)).thenReturn(Optional.of(existing));

        assertThatThrownBy(() -> documentService.changeStatus(1L, StatusChangeDto.builder().status(DONE).build()))
                .isInstanceOf(InvalidStatusChangeException.class);
        assertThat(existing.getStatus()).isEqualTo(RECEIVED);
        assertThat(existing.getHistory()).isEmpty();
    }

    @Test
    void getHistory_returnsHistoryEntriesOfDocument() {
        DocumentEntity existing = document(1L, "Invoice");
        existing.getHistory().add(DocumentHistoryEntity.builder().status(IN_REVIEW).comment("Review started").build());
        existing.getHistory().add(DocumentHistoryEntity.builder().status(RECEIVED).comment("Document created").build());
        when(documentRepository.findById(1L)).thenReturn(Optional.of(existing));

        List<DocumentHistoryDto> result = documentService.getHistory(1L);

        assertThat(result).extracting(DocumentHistoryDto::getStatus).containsExactly(IN_REVIEW, RECEIVED);
    }

    private static DocumentUploadDto pdfUpload() {
        return DocumentUploadDto.builder()
                .fileName("invoice.pdf")
                .fileContent("%PDF-1.4 content".getBytes(StandardCharsets.UTF_8))
                .build();
    }

    private static DocumentEntity document(Long id, String title) {
        return DocumentEntity.builder()
                .id(id)
                .title(title)
                .status(RECEIVED)
                .history(new ArrayList<>())
                .build();
    }
}