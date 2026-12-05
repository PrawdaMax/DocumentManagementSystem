package at.fhtw.paperlessbatch.xml;

import at.fhtw.paperlessbatch.xml.AccessLog.DocumentAccess;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.xml.sax.SAXException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AccessLogParserTest {

    @TempDir
    Path folder;

    private AccessLogParser parser;

    @BeforeEach
    void setUp() throws SAXException {
        parser = new AccessLogParser();
    }

    @Test
    void parsesSampleFile() {
        AccessLog accessLog = parser.parse(Path.of("samples/access-log-2026-12-01.xml"));

        assertThat(accessLog.source()).isEqualTo("intranet");
        assertThat(accessLog.date()).isEqualTo(LocalDate.of(2026, 12, 1));
        assertThat(accessLog.accesses()).containsExactly(
                new DocumentAccess(1, 12), new DocumentAccess(2, 3), new DocumentAccess(3, 7));
    }

    @Test
    void parsesAccessLogWithoutEntries() throws IOException {
        Path file = write("<accessLog source='intranet' date='2026-12-01'/>");

        assertThat(parser.parse(file).accesses()).isEmpty();
    }

    @Test
    void rejectsInvalidSampleFile() {
        assertRejected(Path.of("samples/access-log-invalid.xml"), "date");
    }

    @Test
    void rejectsNegativeCount() throws IOException {
        Path file = write("""
                <accessLog source='intranet' date='2026-12-01'>
                    <access documentId='1' count='-5'/>
                </accessLog>
                """);

        assertRejected(file, "-5");
    }

    @Test
    void rejectsSameDocumentTwice() throws IOException {
        Path file = write("""
                <accessLog source='intranet' date='2026-12-01'>
                    <access documentId='1' count='1'/>
                    <access documentId='1' count='2'/>
                </accessLog>
                """);

        assertRejected(file, "oneEntryPerDocument");
    }

    @Test
    void rejectsFileThatIsNotXml() throws IOException {
        assertRejected(write("not xml"), "access-log.xml is not a valid access log");
    }

    @Test
    void rejectsExternalDtd() throws IOException {
        Files.writeString(folder.resolve("external.dtd"), "<!ELEMENT accessLog ANY>");
        Path file = write("""
                <!DOCTYPE accessLog SYSTEM "external.dtd">
                <accessLog source='intranet' date='2026-12-01'/>
                """);

        assertRejected(file, "external.dtd");
    }

    private Path write(String xml) throws IOException {
        return Files.writeString(folder.resolve("access-log.xml"), xml);
    }

    private void assertRejected(Path file, String reason) {
        assertThatThrownBy(() -> parser.parse(file))
                .isInstanceOf(InvalidAccessLogException.class)
                .hasMessageContaining(reason);
    }
}
