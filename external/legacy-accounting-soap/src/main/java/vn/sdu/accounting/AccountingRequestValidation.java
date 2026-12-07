package vn.sdu.accounting;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.transform.dom.DOMSource;
import javax.xml.validation.Schema;
import javax.xml.validation.SchemaFactory;
import org.apache.cxf.binding.soap.Soap11;
import org.apache.cxf.binding.soap.SoapFault;
import org.apache.cxf.binding.soap.SoapMessage;
import org.apache.cxf.binding.soap.interceptor.AbstractSoapInterceptor;
import org.apache.cxf.phase.Phase;
import org.w3c.dom.Element;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;
import sdu.legacy.accounting.v1.FaultCodeType;

final class AccountingRequestValidation extends AbstractSoapInterceptor {
    private static final int MAX_BYTES = 65_536;
    private static final String SOAP = Soap11.getInstance().getNamespace();
    private final Schema schema;

    AccountingRequestValidation() throws SAXException {
        super(Phase.RECEIVE);
        var factory = SchemaFactory.newInstance(XMLConstants.W3C_XML_SCHEMA_NS_URI);
        factory.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setProperty(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        schema = factory.newSchema(AccountingRequestValidation.class.getResource("/xsd/accounting-v1.xsd"));
    }

    @Override
    public void handleMessage(SoapMessage message) {
        try {
            var input = message.getContent(InputStream.class);
            byte[] bytes = input.readNBytes(MAX_BYTES + 1);
            if (bytes.length > MAX_BYTES) throw fault(FaultCodeType.INVALID_REQUEST, "SOAP request exceeds size limit");
            Element payload = payload(bytes);
            try {
                schema.newValidator().validate(new DOMSource(payload));
            } catch (SAXException invalid) {
                throw fault(FaultCodeType.SCHEMA_VALIDATION_FAILED, "SOAP request failed schema validation");
            }
            message.setContent(InputStream.class, new ByteArrayInputStream(bytes));
        } catch (SAXException | IOException invalid) {
            throw fault(FaultCodeType.INVALID_REQUEST, "Invalid SOAP request");
        } catch (ParserConfigurationException configuration) {
            throw fault(FaultCodeType.INTERNAL_ERROR, "SOAP parser unavailable");
        }
    }

    private static Element payload(byte[] bytes) throws ParserConfigurationException, IOException, SAXException {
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
        if (named(envelope, "Envelope")) {
            var body = firstElement(envelope);
            if (named(body, "Header")) body = nextElement(body);
            if (named(body, "Body") && nextElement(body) == null) {
                var operation = firstElement(body);
                if (operation != null && nextElement(operation) == null
                        && AccountingApplication.NAMESPACE.equals(operation.getNamespaceURI())
                        && ("SubmitPayment".equals(operation.getLocalName())
                        || "GetPaymentStatus".equals(operation.getLocalName()))) return operation;
            }
        }
        throw fault(FaultCodeType.INVALID_REQUEST, "Invalid SOAP envelope or operation");
    }

    private static boolean named(Element element, String name) {
        return element != null && SOAP.equals(element.getNamespaceURI()) && name.equals(element.getLocalName());
    }

    private static Element firstElement(Element parent) {
        for (var child = parent.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child instanceof Element element) return element;
            requireWhitespace(child);
        }
        return null;
    }

    private static Element nextElement(Element current) {
        for (var sibling = current.getNextSibling(); sibling != null; sibling = sibling.getNextSibling()) {
            if (sibling instanceof Element element) return element;
            requireWhitespace(sibling);
        }
        return null;
    }

    private static void requireWhitespace(org.w3c.dom.Node node) {
        if ((node.getNodeType() == org.w3c.dom.Node.TEXT_NODE
                || node.getNodeType() == org.w3c.dom.Node.CDATA_SECTION_NODE) && !node.getNodeValue().isBlank()) {
            throw fault(FaultCodeType.INVALID_REQUEST, "Unexpected SOAP text");
        }
    }

    private static SoapFault fault(FaultCodeType code, String description) {
        var version = Soap11.getInstance();
        var fault = new SoapFault(description, code == FaultCodeType.INTERNAL_ERROR
                ? version.getReceiver() : version.getSender());
        var detail = fault.getOrCreateDetail();
        var document = detail.getOwnerDocument();
        var accounting = document.createElementNS(AccountingApplication.NAMESPACE, "AccountingFault");
        for (String field : new String[]{"code", "message"}) {
            var value = document.createElementNS(AccountingApplication.NAMESPACE, field);
            value.setTextContent(field.equals("code") ? code.value() : description);
            accounting.appendChild(value);
        }
        detail.appendChild(accounting);
        return fault;
    }
}
