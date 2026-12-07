package vn.sdu.integration.adapters.accounting;

import jakarta.xml.bind.JAXBContext;
import jakarta.xml.bind.JAXBException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.transform.dom.DOMResult;
import javax.xml.validation.Schema;
import javax.xml.validation.SchemaFactory;
import org.apache.camel.component.cxf.common.CxfPayload;
import org.apache.cxf.binding.soap.Soap11;
import org.apache.cxf.helpers.DOMUtils;
import org.apache.cxf.message.Message;
import org.apache.cxf.phase.AbstractPhaseInterceptor;
import org.apache.cxf.phase.Phase;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;
import sdu.legacy.accounting.v1.AccountingFault;
import sdu.legacy.accounting.v1.ObjectFactory;

final class AccountingSoapBinding extends AbstractPhaseInterceptor<Message> {
    static final String NAMESPACE = "urn:sdu:legacy:accounting:v1";
    private static final String SOAP = Soap11.getInstance().getNamespace();
    private static final int MAX_BYTES = 65_536;
    private final JAXBContext binding;
    private final Schema schema;

    AccountingSoapBinding() throws JAXBException, SAXException {
        super(Phase.RECEIVE);
        binding = JAXBContext.newInstance(ObjectFactory.class);
        var factory = SchemaFactory.newInstance(XMLConstants.W3C_XML_SCHEMA_NS_URI);
        factory.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setProperty(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        schema = factory.newSchema(AccountingSoapBinding.class.getResource("/xsd/accounting-v1.xsd"));
    }

    CxfPayload<?> request(Object request) {
        try {
            var marshaller = binding.createMarshaller();
            marshaller.setSchema(schema);
            var result = new DOMResult();
            marshaller.marshal(request, result);
            return new CxfPayload<>(List.of(), List.of((Element) result.getNode().getFirstChild()));
        } catch (JAXBException invalid) {
            throw new Failure("SCHEMA_VALIDATION_FAILED", false, false);
        }
    }

    <T> T response(CxfPayload<?> response, Class<T> type) {
        if (response == null || response.getBodySources().size() != 1) throw invalidResponse();
        try {
            var unmarshaller = binding.createUnmarshaller();
            unmarshaller.setSchema(schema);
            var value = unmarshaller.unmarshal(response.getBodySources().getFirst());
            if (!type.isInstance(value)) throw invalidResponse();
            return type.cast(value);
        } catch (JAXBException invalid) {
            throw invalidResponse();
        }
    }

    @Override
    public void handleMessage(Message message) {
        InputStream stream = message.getContent(InputStream.class);
        int status = message.get(Message.RESPONSE_CODE) instanceof Integer code ? code : 0;
        if (stream == null) throw transportStatus(status);
        try (stream) {
            byte[] bytes = stream.readNBytes(MAX_BYTES + 1);
            if (bytes.length == 0) throw transportStatus(status);
            if (bytes.length > MAX_BYTES) throw invalidResponse();
            var payload = payload(bytes);
            if (named(payload, SOAP, "Fault")) throw soapFault(payload);
            if (status < 200 || status >= 300) throw transportStatus(status);
            message.setContent(InputStream.class, new ByteArrayInputStream(bytes));
        } catch (IOException interrupted) {
            throw new Failure("ACCOUNTING_UNAVAILABLE", true, true);
        } catch (SAXException | ParserConfigurationException invalid) {
            if (status == 401 || status == 403 || status >= 502) throw transportStatus(status);
            throw invalidResponse();
        }
    }

    private Failure soapFault(Element payload) {
        var code = DOMUtils.getFirstChildWithName(payload, "", "faultcode");
        var description = DOMUtils.getFirstChildWithName(payload, "", "faultstring");
        if (code == null || code.getTextContent().isBlank() || description == null) return invalidResponse();
        var detail = DOMUtils.getFirstChildWithName(payload, "", "detail");
        var fault = detail == null ? null : DOMUtils.getFirstElement(detail);
        if (!named(fault, NAMESPACE, "AccountingFault") || DOMUtils.getNextElement(fault) != null) {
            return invalidResponse();
        }
        try {
            var unmarshaller = binding.createUnmarshaller();
            unmarshaller.setSchema(schema);
            if (unmarshaller.unmarshal(fault) instanceof AccountingFault typed) {
                return switch (typed.getCode()) {
                    case TEMPORARY_UNAVAILABLE -> new Failure(typed.getCode().value(), true, true);
                    case INTERNAL_ERROR -> new Failure(typed.getCode().value(), true, false);
                    default -> new Failure(typed.getCode().value(), false, false);
                };
            }
            return invalidResponse();
        } catch (JAXBException invalid) {
            return invalidResponse();
        }
    }

    private static Element payload(byte[] bytes) throws ParserConfigurationException, SAXException, IOException {
        var factory = DocumentBuilderFactory.newDefaultInstance();
        factory.setNamespaceAware(true);
        factory.setXIncludeAware(false);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        var builder = factory.newDocumentBuilder();
        builder.setErrorHandler(new DefaultHandler());
        var envelope = builder.parse(new ByteArrayInputStream(bytes)).getDocumentElement();
        requireElementContent(envelope);
        var body = DOMUtils.getFirstElement(envelope);
        if (named(body, SOAP, "Header")) body = DOMUtils.getNextElement(body);
        if (!named(envelope, SOAP, "Envelope") || !named(body, SOAP, "Body")
                || DOMUtils.getNextElement(body) != null) throw invalidResponse();
        requireElementContent(body);
        var operation = DOMUtils.getFirstElement(body);
        if (operation == null || DOMUtils.getNextElement(operation) != null) throw invalidResponse();
        return operation;
    }

    private static void requireElementContent(Element container) {
        for (var node = container.getFirstChild(); node != null; node = node.getNextSibling()) {
            if ((node.getNodeType() == Node.TEXT_NODE || node.getNodeType() == Node.CDATA_SECTION_NODE)
                    && !node.getNodeValue().isBlank()) throw invalidResponse();
        }
    }

    private static boolean named(Element element, String namespace, String local) {
        return element != null && namespace.equals(element.getNamespaceURI()) && local.equals(element.getLocalName());
    }

    static Failure transportStatus(int status) {
        if (status == 401 || status == 403) return new Failure("ACCOUNTING_UNAUTHORIZED", false, false);
        if (status >= 500) return new Failure("ACCOUNTING_UNAVAILABLE", true, true);
        return invalidResponse();
    }

    static Failure invalidResponse() {
        return new Failure("ACCOUNTING_INVALID_RESPONSE", true, false);
    }

    static final class Failure extends RuntimeException {
        final boolean retryable;
        final boolean connectivity;

        Failure(String code, boolean retryable, boolean connectivity) {
            super(code);
            this.retryable = retryable;
            this.connectivity = connectivity;
        }
    }
}
