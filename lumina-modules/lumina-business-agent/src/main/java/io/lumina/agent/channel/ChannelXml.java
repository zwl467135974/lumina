package io.lumina.agent.channel;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * 回调报文里的 XML 解析（企业微信消息体）
 *
 * <p>回调报文来自外部，解析器一律关闭 DTD 与外部实体（防 XXE）。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public final class ChannelXml {

    private ChannelXml() {
    }

    /**
     * @throws IllegalArgumentException 报文不是合法 XML 或含 DTD
     */
    public static Document parse(String xml) {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            factory.setNamespaceAware(false);
            DocumentBuilder builder = factory.newDocumentBuilder();
            builder.setEntityResolver((publicId, systemId) -> new InputSource(new ByteArrayInputStream(new byte[0])));
            return builder.parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
        } catch (ParserConfigurationException | SAXException | IOException e) {
            throw new IllegalArgumentException("报文不是合法的 XML", e);
        }
    }

    /** 第一个同名元素的文本内容（CDATA 会被自动并入），不存在返回 null */
    public static String text(Document document, String tag) {
        NodeList nodes = document.getElementsByTagName(tag);
        if (nodes.getLength() == 0) {
            return null;
        }
        String text = nodes.item(0).getTextContent();
        return text == null ? null : text.trim();
    }

    /** 是否存在同名元素（空元素也要算存在） */
    public static boolean has(Document document, String tag) {
        return document.getElementsByTagName(tag).getLength() > 0 && document.getElementsByTagName(tag).item(0) instanceof Element;
    }
}
