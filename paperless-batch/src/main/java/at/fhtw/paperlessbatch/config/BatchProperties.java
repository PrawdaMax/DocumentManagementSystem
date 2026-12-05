package at.fhtw.paperlessbatch.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.nio.file.Path;

@ConfigurationProperties(prefix = "batch")
public record BatchProperties(Path inputDir, Path archiveDir, Path errorDir, String filePattern) {
}
