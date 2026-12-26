package com.codementor.course.handout;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;
import org.xml.sax.ErrorHandler;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;

/**
 * XML parsing for Office parts with DTDs, external entities and XInclude switched off (XXE). The JDK's own
 * parser is used explicitly, so a different implementation on the IDE class path cannot ignore the settings.
 */
final class SafeXml {
    private static volatile DocumentBuilderFactory sharedFactory;

    private SafeXml() {}

    static Document parse(byte[] xml) throws HandoutException {
        DocumentBuilder builder = builder();
        try {
            return builder.parse(new ByteArrayInputStream(xml));
        } catch (SAXException error) {
            String message = String.valueOf(error.getMessage());
            if (message.contains("DOCTYPE") || message.contains("DTD") || message.contains("ENTITY")) {
                throw new HandoutException(HandoutException.XML_DECLARATION, error);
            }
            throw new HandoutException(HandoutException.UNREADABLE, error);
        } catch (IOException | RuntimeException error) {
            throw new HandoutException(HandoutException.UNREADABLE, error);
        }
    }

    private static DocumentBuilderFactory factory() throws ParserConfigurationException {
        DocumentBuilderFactory existing = sharedFactory;
        if (existing != null) return existing;
        synchronized (SafeXml.class) {
            if (sharedFactory != null) return sharedFactory;
            DocumentBuilderFactory factory = DocumentBuilderFactory.newDefaultInstance();
            factory.setNamespaceAware(true);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            sharedFactory = factory;
            return factory;
        }
    }

    private static DocumentBuilder builder() throws HandoutException {
        try {
            DocumentBuilderFactory factory = factory();
            DocumentBuilder builder;
            synchronized (factory) {
                builder = factory.newDocumentBuilder();
            }
            builder.setEntityResolver((publicId, systemId) -> new InputSource(new StringReader("")));
            builder.setErrorHandler(new ErrorHandler() {
                @Override public void warning(SAXParseException exception) {}

                @Override public void error(SAXParseException exception) throws SAXException { throw exception; }

                @Override public void fatalError(SAXParseException exception) throws SAXException { throw exception; }
            });
            return builder;
        } catch (ParserConfigurationException | IllegalArgumentException unsupported) {
            // Without these protections the part is not parsed at all.
            throw new HandoutException(HandoutException.XML_DECLARATION, unsupported);
        }
    }

    // ------------------------------------------------------------------ navigation by local name

    /** Element children of {@code parent}, in document order. */
    static List<Element> children(Node parent) {
        List<Element> result = new ArrayList<>();
        if (parent == null) return result;
        for (Node child = parent.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child instanceof Element element) result.add(element);
        }
        return result;
    }

    static Element child(Node parent, String localName) {
        if (parent == null) return null;
        for (Node child = parent.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child instanceof Element element && localName.equals(name(element))) return element;
        }
        return null;
    }

    /** Follows a path of local names, e.g. {@code path(slide, "cSld", "spTree")}. */
    static Element path(Node from, String... localNames) {
        Node current = from;
        for (String localName : localNames) {
            current = child(current, localName);
            if (current == null) return null;
        }
        return (Element) current;
    }

    /** Local name; namespaces are not compared, so Strict OOXML packages read the same way. */
    static String name(Node node) {
        String local = node.getLocalName();
        return local != null ? local : node.getNodeName();
    }

    /** Attribute by local name; {@code qualified} picks the prefixed one (r:id) over a plain one (id). */
    static String attr(Element element, String localName, boolean qualified) {
        NamedNodeMap attributes = element.getAttributes();
        for (int i = 0; i < attributes.getLength(); i++) {
            Node attribute = attributes.item(i);
            boolean prefixed = attribute.getNamespaceURI() != null && !attribute.getNamespaceURI().isEmpty();
            if (localName.equals(name(attribute)) && prefixed == qualified) return attribute.getNodeValue();
        }
        return "";
    }

    static String attr(Element element, String localName) {
        String plain = attr(element, localName, false);
        return plain.isEmpty() ? attr(element, localName, true) : plain;
    }
}
