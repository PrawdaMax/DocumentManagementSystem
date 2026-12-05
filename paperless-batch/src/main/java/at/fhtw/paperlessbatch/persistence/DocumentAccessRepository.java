package at.fhtw.paperlessbatch.persistence;

import org.springframework.data.jpa.repository.JpaRepository;

public interface DocumentAccessRepository extends JpaRepository<DocumentAccessEntity, Long> {
}
