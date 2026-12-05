package at.fhtw.paperlessbatch.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

@Entity
@Table(name = "document_access",
        uniqueConstraints = @UniqueConstraint(columnNames = {"document_id", "access_date", "source_system"}))
@Getter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class DocumentAccessEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Long documentId;

    @Column(nullable = false)
    private LocalDate accessDate;

    @Column(nullable = false, length = 100)
    private String sourceSystem;

    @Column(nullable = false)
    private int accessCount;

    @Column(nullable = false)
    private String fileName;

    @Column(nullable = false, updatable = false)
    private Instant importedAt;

    @PrePersist
    void onCreate() {
        importedAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
    }
}
