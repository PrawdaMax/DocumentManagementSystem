package at.fhtw.paperlessbatch.xml;

import com.fasterxml.jackson.annotation.JsonProperty;
import tools.jackson.dataformat.xml.annotation.JacksonXmlElementWrapper;

import java.time.LocalDate;
import java.util.List;

public record AccessLog(
        String source,
        LocalDate date,
        @JsonProperty("access") @JacksonXmlElementWrapper(useWrapping = false) List<DocumentAccess> accesses) {

    public AccessLog {
        accesses = accesses == null ? List.of() : accesses;
    }

    public record DocumentAccess(long documentId, int count) {
    }
}
