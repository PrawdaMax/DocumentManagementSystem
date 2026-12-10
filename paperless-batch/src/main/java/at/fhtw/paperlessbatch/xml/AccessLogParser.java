package at.fhtw.paperlessbatch.xml;

import org.springframework.stereotype.Component;
import org.xml.sax.SAXException;
import tools.jackson.core.JacksonException;
import tools.jackson.dataformat.xml.XmlMapper;

import javax.xml.XMLConstants;
import javax.xml.transform.stream.StreamSource;
import javax.xml.validation.Schema;
import javax.xml.validation.SchemaFactory;
import javax.xml.validation.Validator;
import java.io.IOException;
import java.nio.file.Path;

@Component
public class AccessLogParser {

    private final XmlMapper xmlMapper = new XmlMapper();
    private final Schema schema;

    public AccessLogParser() throws SAXException {
        schema = SchemaFactory.newInstance(XMLConstants.W3C_XML_SCHEMA_NS_URI)
                .newSchema(getClass().getResource("/access-log.xsd"));
    }

    public AccessLog parse(Path file) {
        try {
            validate(file);
            return xmlMapper.readValue(file.toFile(), AccessLog.class);
        } catch (SAXException | IOException | JacksonException e) {
            throw new InvalidAccessLogException(file.getFileName() + " is not a valid access log: " + e.getMessage(), e);
        }
    }

    private void validate(Path file) throws SAXException, IOException {
        Validator validator = schema.newValidator();
        validator.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        validator.setProperty(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        validator.validate(new StreamSource(file.toFile()));
    }
}
