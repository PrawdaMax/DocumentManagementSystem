package at.fhtw.paperlessbatch.business;

import at.fhtw.paperlessbatch.config.BatchProperties;
import at.fhtw.paperlessbatch.persistence.DocumentAccessEntity;
import at.fhtw.paperlessbatch.persistence.DocumentAccessRepository;
import at.fhtw.paperlessbatch.xml.AccessLog;
import at.fhtw.paperlessbatch.xml.AccessLogParser;
import at.fhtw.paperlessbatch.xml.InvalidAccessLogException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.stream.Stream;

@Slf4j
@Service
@RequiredArgsConstructor
public class AccessLogImportService {

    private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    private final AccessLogParser parser;
    private final DocumentAccessRepository repository;
    private final BatchProperties properties;

    public void importAll() {
        List<Path> files = findFiles();
        log.info("Found {} access log file(s) matching '{}' in {}",
                files.size(), properties.filePattern(), properties.inputDir().toAbsolutePath());
        for (Path file : files) {
            importFile(file);
        }
    }

    private void importFile(Path file) {
        String fileName = file.getFileName().toString();
        try {
            AccessLog accessLog = parser.parse(file);
            repository.saveAll(toEntities(accessLog, fileName));
            moveTo(file, properties.archiveDir());
            log.info("Imported {} access entries from {}", accessLog.accesses().size(), fileName);
        } catch (InvalidAccessLogException | DataIntegrityViolationException e) {
            log.error("Could not import {}, moving it to {}: {}", fileName, properties.errorDir(), e.getMessage());
            moveTo(file, properties.errorDir());
        }
    }

    private List<DocumentAccessEntity> toEntities(AccessLog accessLog, String fileName) {
        return accessLog.accesses().stream()
                .map(access -> DocumentAccessEntity.builder()
                        .documentId(access.documentId())
                        .accessDate(accessLog.date())
                        .sourceSystem(accessLog.source())
                        .accessCount(access.count())
                        .fileName(fileName)
                        .build())
                .toList();
    }

    private List<Path> findFiles() {
        PathMatcher matcher = FileSystems.getDefault().getPathMatcher("glob:" + properties.filePattern());
        try {
            Files.createDirectories(properties.inputDir());
            try (Stream<Path> files = Files.list(properties.inputDir())) {
                return files.filter(Files::isRegularFile)
                        .filter(file -> matcher.matches(file.getFileName()))
                        .sorted()
                        .toList();
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read input folder " + properties.inputDir(), e);
        }
    }

    private void moveTo(Path file, Path folder) {
        try {
            Files.createDirectories(folder);
            String target = LocalDateTime.now().format(TIMESTAMP) + "_" + file.getFileName();
            Files.move(file, folder.resolve(target));
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot move " + file + " to " + folder, e);
        }
    }
}
