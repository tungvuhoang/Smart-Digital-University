package vn.sdu.infrastructure;

import java.io.StringReader;
import java.nio.file.Path;
import javax.xml.XMLConstants;
import javax.xml.parsers.SAXParserFactory;
import javax.xml.transform.sax.SAXSource;
import javax.xml.validation.Schema;
import javax.xml.validation.SchemaFactory;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

import static org.junit.jupiter.api.Assertions.assertThrows;

class SoapContractTest {
    private static final String PAYMENT = """
            <SubmitPayment xmlns="urn:sdu:legacy:accounting:v1">
              <paymentId>00000000-0000-0000-0000-000000000001</paymentId>
              <invoiceId>00000000-0000-0000-0000-000000000002</invoiceId>
              <amountVnd>450000</amountVnd>
              <paidAt>2026-11-27T00:00:00Z</paidAt>
            </SubmitPayment>
            """;
    private static Schema schema;

    @BeforeAll
    static void loadSchema() throws SAXException {
        SchemaFactory factory = SchemaFactory.newInstance(XMLConstants.W3C_XML_SCHEMA_NS_URI);
        factory.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setProperty(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        schema = factory.newSchema(Path.of(System.getProperty("sdu.repository.root"),
                "contracts/xsd/accounting-v1.xsd").toFile());
    }

    @Test
    void validPayment() throws Exception {
        validate(PAYMENT);
    }

    @Test
    void rejectMissingPaidAt() {
        assertThrows(SAXException.class,
                () -> validate(PAYMENT.replace("<paidAt>2026-11-27T00:00:00Z</paidAt>", "")));
    }

    @Test
    void rejectExternalEntity() {
        String document = """
                <!DOCTYPE SubmitPayment [<!ENTITY value SYSTEM "file:///not-readable-by-contract-tests">]>
                """ + PAYMENT.replace("450000", "&value;");
        assertThrows(SAXException.class, () -> validate(document));
    }

    private static void validate(String xml) throws Exception {
        SAXParserFactory parser = SAXParserFactory.newInstance();
        parser.setNamespaceAware(true);
        parser.setXIncludeAware(false);
        parser.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        parser.setFeature("http://xml.org/sax/features/external-general-entities", false);
        parser.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        var validator = schema.newValidator();
        validator.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        validator.setProperty(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        validator.validate(new SAXSource(parser.newSAXParser().getXMLReader(),
                new InputSource(new StringReader(xml))));
    }
}
