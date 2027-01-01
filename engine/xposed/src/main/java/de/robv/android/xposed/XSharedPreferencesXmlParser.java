/*
 * Copyright (C) 2026 ModLab Sandbox Contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package de.robv.android.xposed;

import android.util.Xml;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserException;
import org.xmlpull.v1.XmlPullParserFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import javax.xml.parsers.DocumentBuilderFactory;

/**
 * Parses Android SharedPreferences XML files using standard {@link XmlPullParser} on Android
 * (with a hardened DOM fallback for pure-JVM unit tests where {@link Xml#newPullParser()} is stubbed).
 */
final class XSharedPreferencesXmlParser {
    private XSharedPreferencesXmlParser() {}

    static Map<String, Object> parse(InputStream input) throws Exception {
        XmlPullParser parser = createPullParser();
        if (parser != null) {
            return parseWithPullParser(input, parser);
        }
        return parseWithDomFallback(input);
    }

    static Map<String, Object> parseWithPullParser(InputStream input, XmlPullParser parser)
            throws XmlPullParserException, IOException {
        Map<String, Object> result = new HashMap<>();
        parser.setInput(input, StandardCharsets.UTF_8.name());
        int eventType = parser.getEventType();
        while (eventType != XmlPullParser.END_DOCUMENT) {
            if (eventType == XmlPullParser.START_TAG && parser.getDepth() == 2) {
                String tag = parser.getName();
                if (!"map".equals(tag)) {
                    readEntryFromPullParser(parser, tag, result);
                }
            }
            eventType = parser.next();
        }
        return result;
    }

    private static void readEntryFromPullParser(
            XmlPullParser parser, String tag, Map<String, Object> out)
            throws XmlPullParserException, IOException {
        String name = parser.getAttributeValue(null, "name");
        if (name == null) {
            return;
        }
        switch (tag) {
            case "string":
                out.put(name, safeNextText(parser));
                break;
            case "int":
                parseIntValue(name, parser.getAttributeValue(null, "value"), out);
                break;
            case "long":
                parseLongValue(name, parser.getAttributeValue(null, "value"), out);
                break;
            case "float":
                parseFloatValue(name, parser.getAttributeValue(null, "value"), out);
                break;
            case "boolean":
                parseBooleanValue(name, parser.getAttributeValue(null, "value"), out);
                break;
            case "set":
                out.put(name, readStringSetFromPullParser(parser));
                break;
            case "null":
                out.remove(name);
                break;
            default:
                break;
        }
    }

    private static Set<String> readStringSetFromPullParser(XmlPullParser parser)
            throws XmlPullParserException, IOException {
        Set<String> values = new HashSet<>();
        int depth = parser.getDepth();
        int eventType = parser.next();
        while (eventType != XmlPullParser.END_DOCUMENT) {
            if (eventType == XmlPullParser.END_TAG && parser.getDepth() == depth) {
                break;
            }
            if (eventType == XmlPullParser.START_TAG && "string".equals(parser.getName())) {
                values.add(safeNextText(parser));
            }
            eventType = parser.next();
        }
        return values;
    }

    private static String safeNextText(XmlPullParser parser)
            throws XmlPullParserException, IOException {
        String text = parser.nextText();
        return text != null ? text : "";
    }

    private static XmlPullParser createPullParser() {
        try {
            XmlPullParser androidParser = Xml.newPullParser();
            if (androidParser != null) {
                return androidParser;
            }
        } catch (Throwable ignored) {
            // Fall through to standard XmlPullParserFactory or JVM DOM fallback.
        }
        try {
            return XmlPullParserFactory.newInstance().newPullParser();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Map<String, Object> parseWithDomFallback(InputStream input) throws Exception {
        Map<String, Object> result = new HashMap<>();
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setXIncludeAware(false);
        factory.setExpandEntityReferences(false);
        Document doc = factory.newDocumentBuilder().parse(input);
        Element root = doc.getDocumentElement();
        if (root == null) {
            return result;
        }
        NodeList children = root.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node node = children.item(i);
            if (!(node instanceof Element)) {
                continue;
            }
            Element elem = (Element) node;
            String name = elem.getAttribute("name");
            if (name == null || name.isEmpty() && !elem.hasAttribute("name")) {
                continue;
            }
            readDomElement(elem, name, result);
        }
        return result;
    }

    private static void readDomElement(Element elem, String name, Map<String, Object> out) {
        switch (elem.getTagName()) {
            case "string":
                String text = elem.getTextContent();
                out.put(name, text != null ? text : "");
                break;
            case "int":
                parseIntValue(name, elem.getAttribute("value"), out);
                break;
            case "long":
                parseLongValue(name, elem.getAttribute("value"), out);
                break;
            case "float":
                parseFloatValue(name, elem.getAttribute("value"), out);
                break;
            case "boolean":
                parseBooleanValue(name, elem.getAttribute("value"), out);
                break;
            case "set":
                Set<String> set = new HashSet<>();
                NodeList items = elem.getChildNodes();
                for (int j = 0; j < items.getLength(); j++) {
                    Node item = items.item(j);
                    if (item instanceof Element && "string".equals(((Element) item).getTagName())) {
                        String val = item.getTextContent();
                        set.add(val != null ? val : "");
                    }
                }
                out.put(name, set);
                break;
            case "null":
                out.remove(name);
                break;
            default:
                break;
        }
    }

    private static void parseIntValue(String name, String raw, Map<String, Object> out) {
        if (raw == null) {
            return;
        }
        try {
            out.put(name, Integer.parseInt(raw));
        } catch (NumberFormatException ignored) {
            // Skip malformed entry while keeping remaining preferences intact.
        }
    }

    private static void parseLongValue(String name, String raw, Map<String, Object> out) {
        if (raw == null) {
            return;
        }
        try {
            out.put(name, Long.parseLong(raw));
        } catch (NumberFormatException ignored) {
            // Skip malformed entry while keeping remaining preferences intact.
        }
    }

    private static void parseFloatValue(String name, String raw, Map<String, Object> out) {
        if (raw == null) {
            return;
        }
        try {
            out.put(name, Float.parseFloat(raw));
        } catch (NumberFormatException ignored) {
            // Skip malformed entry while keeping remaining preferences intact.
        }
    }

    private static void parseBooleanValue(String name, String raw, Map<String, Object> out) {
        if (raw != null) {
            out.put(name, Boolean.parseBoolean(raw));
        }
    }
}
