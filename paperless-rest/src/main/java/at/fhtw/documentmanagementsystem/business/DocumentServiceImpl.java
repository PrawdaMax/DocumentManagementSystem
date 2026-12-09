package at.fhtw.documentmanagementsystem.business;

import at.fhtw.documentmanagementsystem.business.dto.DocumentDto;
import at.fhtw.documentmanagementsystem.business.dto.DocumentFileDto;
import at.fhtw.documentmanagementsystem.business.dto.DocumentHistoryDto;
import at.fhtw.documentmanagementsystem.business.dto.DocumentUpdateDto;
import at.fhtw.documentmanagementsystem.business.dto.DocumentUploadDto;
import at.fhtw.documentmanagementsystem.business.dto.StatusChangeDto;
import at.fhtw.documentmanagementsystem.business.exception.DocumentLockedException;
import at.fhtw.documentmanagementsystem.business.exception.DocumentNotReadyException;
import at.fhtw.documentmanagementsystem.business.exception.InvalidStatusChangeException;
import at.fhtw.documentmanagementsystem.business.exception.ResourceNotFoundException;
import at.fhtw.documentmanagementsystem.business.mapper.DocumentHistoryMapper;
import at.fhtw.documentmanagementsystem.business.mapper.DocumentMapper;
import at.fhtw.documentmanagementsystem.business.validation.DocumentUploadValidator;
import at.fhtw.documentmanagementsystem.messaging.GenAiMessage;
import at.fhtw.documentmanagementsystem.messaging.IndexMessage;
import at.fhtw.documentmanagementsystem.messaging.MessagePublisher;
import at.fhtw.documentmanagementsystem.messaging.OcrMessage;
import at.fhtw.documentmanagementsystem.persistence.entity.DocumentEntity;
import at.fhtw.documentmanagementsystem.persistence.entity.DocumentHistoryEntity;
import at.fhtw.documentmanagementsystem.persistence.entity.DocumentStatus;
import at.fhtw.documentmanagementsystem.persistence.repository.DocumentRepository;
import at.fhtw.documentmanagementsystem.search.SearchIndex;
import at.fhtw.documentmanagementsystem.storage.FileStorage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import static at.fhtw.documentmanagementsystem.persistence.entity.DocumentStatus.ARCHIVED;
import static at.fhtw.documentmanagementsystem.persistence.entity.DocumentStatus.DONE;
import static at.fhtw.documentmanagementsystem.persistence.entity.DocumentStatus.IN_REVIEW;
import static at.fhtw.documentmanagementsystem.persistence.entity.DocumentStatus.PROCESSING;
import static at.fhtw.documentmanagementsystem.persistence.entity.DocumentStatus.RECEIVED;
import static at.fhtw.documentmanagementsystem.persistence.entity.DocumentStatus.REJECTED;

@Slf4j
@Service
@Transactional
@RequiredArgsConstructor
public class DocumentServiceImpl implements DocumentService {

    private static final Map<DocumentStatus, Set<DocumentStatus>> ALLOWED_STATUS_CHANGES = Map.of(
            RECEIVED, Set.of(IN_REVIEW, REJECTED),
            PROCESSING, Set.of(REJECTED),
            IN_REVIEW, Set.of(DONE, REJECTED),
            DONE, Set.of(ARCHIVED),
            REJECTED, Set.of(IN_REVIEW),
            ARCHIVED, Set.of());

    private static final Set<DocumentStatus> DELETABLE_STATUSES = Set.of(RECEIVED, REJECTED);

    private final DocumentRepository documentRepository;
    private final DocumentMapper documentMapper;
    private final DocumentHistoryMapper documentHistoryMapper;
    private final DocumentUploadValidator documentUploadValidator;
    private final MessagePublisher messagePublisher;
    private final FileStorage fileStorage;
    private final SearchIndex searchIndex;

    @Override
    public List<DocumentDto> getAll() {
        log.info("Fetching all documents");
        return documentMapper.mapToDto(documentRepository.findAll());
    }

    @Override
    public DocumentDto getById(Long id) {
        log.info("Fetching document with id: {}", id);
        return documentMapper.mapToDto(findDocument(id));
    }

    @Override
    public DocumentFileDto getFile(Long id) {
        log.info("Loading file of document with id: {}", id);
        DocumentEntity document = findDocument(id);
        if (document.getObjectKey() == null) {
            throw new ResourceNotFoundException("Document with id " + id + " has no stored file");
        }
        return new DocumentFileDto(document.getFileName(), fileStorage.load(document.getObjectKey()));
    }

    @Override
    public DocumentDto upload(DocumentUploadDto uploadDto) {
        log.info("Uploading document with title: {}, fileName: {}", uploadDto.getTitle(), uploadDto.getFileName());
        documentUploadValidator.validate(uploadDto);

        String objectKey = UUID.randomUUID() + ".pdf";
        fileStorage.store(objectKey, uploadDto.getFileContent());
        try {
            DocumentEntity document = documentMapper.mapToEntity(uploadDto);
            document.setObjectKey(objectKey);
            recordStatus(document, RECEIVED, "Document uploaded", uploadDto.getChangedBy());
            recordStatus(document, PROCESSING, "Text recognition and summary started", null);
            DocumentEntity saved = documentRepository.save(document);
            messagePublisher.sendOcrMessage(new OcrMessage(saved.getId(), saved.getFileName(), objectKey));
            log.info("Successfully uploaded document with id: {}", saved.getId());
            return documentMapper.mapToDto(saved);
        } catch (RuntimeException e) {
            log.warn("Upload failed ({}), deleting stored file {}", e.getMessage(), objectKey);
            fileStorage.delete(objectKey);
            throw e;
        }
    }

    @Override
    public DocumentDto update(Long id, DocumentUpdateDto updateDto) {
        log.info("Updating document with id: {}", id);
        DocumentEntity document = findDocument(id);
        ensureEditable(document);
        document.setTitle(updateDto.getTitle());
        if (updateDto.getSummary() != null) {
            document.setSummary(updateDto.getSummary());
            document.setSummaryError(null);
        }
        if (updateDto.getContent() != null) {
            document.setContent(updateDto.getContent());
            document.setOcrError(null);
        }
        DocumentEntity saved = documentRepository.save(document);
        if (saved.getContent() != null) {
            sendIndexMessage(saved);
        }
        return documentMapper.mapToDto(saved);
    }

    @Override
    public void delete(Long id) {
        log.info("Deleting document with id: {}", id);
        DocumentEntity document = findDocument(id);
        if (!DELETABLE_STATUSES.contains(document.getStatus())) {
            throw new DocumentLockedException("Only received or rejected documents can be deleted");
        }
        documentRepository.delete(document);
        if (document.getObjectKey() != null) {
            fileStorage.delete(document.getObjectKey());
        }
        searchIndex.delete(id);
    }

    @Override
    public DocumentDto changeStatus(Long id, StatusChangeDto statusChangeDto) {
        log.info("Changing status for document with id: {} to {}", id, statusChangeDto.getStatus());
        DocumentEntity document = findDocument(id);
        DocumentStatus newStatus = statusChangeDto.getStatus();
        if (!ALLOWED_STATUS_CHANGES.get(document.getStatus()).contains(newStatus)) {
            throw new InvalidStatusChangeException(
                    "Status change from " + document.getStatus() + " to " + newStatus + " is not allowed");
        }
        if (newStatus == REJECTED && isBlank(statusChangeDto.getComment())) {
            throw new InvalidStatusChangeException("Please enter a reason to reject the document");
        }
        recordStatus(document, newStatus, statusChangeDto.getComment(), statusChangeDto.getChangedBy());
        return documentMapper.mapToDto(documentRepository.save(document));
    }

    @Override
    public List<DocumentHistoryDto> getHistory(Long id) {
        log.info("Fetching history for document with id: {}", id);
        return documentHistoryMapper.mapToDto(findDocument(id).getHistory());
    }

    @Override
    public void saveOcrResult(Long id, String content, String error) {
        log.info("Saving OCR result for document with id: {}", id);
        DocumentEntity document = documentRepository.findById(id).orElse(null);
        if (document == null) {
            log.warn("Document with id {} no longer exists, OCR result is ignored", id);
            return;
        }
        if (content == null) {
            // Ohne Text gibt es nichts zu indexieren oder zusammenzufassen, das Dokument geht trotzdem zur Prüfung
            log.warn("OCR for document with id {} failed: {}", id, error);
            document.setOcrError(Objects.requireNonNullElse(error, "Text recognition failed"));
            recordStatus(document, statusAfterProcessing(document), "OCR failed", null);
            documentRepository.save(document);
            return;
        }
        document.setContent(content);
        document.setOcrError(null);
        if (requestSummary(document)) {
            recordStatus(document, document.getStatus(), "OCR completed", null);
        } else {
            recordStatus(document, statusAfterProcessing(document), "OCR completed, no text found", null);
        }
        documentRepository.save(document);
        sendIndexMessage(document);
    }

    @Override
    public void saveSummaryResult(Long id, String summary, String error) {
        log.info("Saving summary result for document with id: {}", id);
        DocumentEntity document = documentRepository.findById(id).orElse(null);
        if (document == null) {
            log.warn("Document with id {} no longer exists, summary result is ignored", id);
            return;
        }
        if (summary != null) {
            document.setSummary(summary);
            document.setSummaryError(null);
            recordStatus(document, statusAfterProcessing(document), "Summary generated", null);
        } else {
            log.warn("Summary for document with id {} failed: {}", id, error);
            document.setSummaryError(Objects.requireNonNullElse(error, "Summary could not be generated"));
            recordStatus(document, statusAfterProcessing(document), "Summary failed", null);
        }
        documentRepository.save(document);
    }

    @Override
    public DocumentDto retrySummary(Long id) {
        log.info("Restarting summary for document with id: {}", id);
        DocumentEntity document = findDocument(id);
        ensureEditable(document);
        if (document.getOcrError() != null) {
            throw new DocumentNotReadyException("Text recognition for document " + id + " failed, there is no text to summarize");
        }
        if (document.getContent() == null) {
            throw new DocumentNotReadyException("Text recognition for document " + id + " is not finished yet");
        }
        recordStatus(document, document.getStatus(), "Summary restarted", null);
        requestSummary(document);
        return documentMapper.mapToDto(documentRepository.save(document));
    }

    private boolean requestSummary(DocumentEntity document) {
        document.setSummary(null);
        if (document.getContent().isBlank()) {
            document.setSummaryError("No text was found, so there is nothing to summarize");
            return false;
        }
        document.setSummaryError(null);
        messagePublisher.sendGenAiMessage(new GenAiMessage(document.getId(), document.getContent()));
        return true;
    }

    private DocumentStatus statusAfterProcessing(DocumentEntity document) {
        return document.getStatus() == PROCESSING ? IN_REVIEW : document.getStatus();
    }

    private void sendIndexMessage(DocumentEntity document) {
        messagePublisher.sendIndexMessage(new IndexMessage(document.getId(), document.getTitle(), document.getContent()));
    }

    private DocumentEntity findDocument(Long id) {
        return documentRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Document with id " + id + " not found"));
    }

    private void ensureEditable(DocumentEntity document) {
        if (document.getStatus() == ARCHIVED) {
            throw new DocumentLockedException("Archived documents cannot be changed");
        }
        if (document.getStatus() == PROCESSING) {
            throw new DocumentLockedException("Documents cannot be changed while they are being processed");
        }
    }

    private void recordStatus(DocumentEntity document, DocumentStatus status, String comment, String changedBy) {
        document.setStatus(status);
        document.getHistory().add(DocumentHistoryEntity.builder()
                .document(document)
                .status(status)
                .comment(comment)
                .changedBy(isBlank(changedBy) ? null : changedBy.trim())
                .build());
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}