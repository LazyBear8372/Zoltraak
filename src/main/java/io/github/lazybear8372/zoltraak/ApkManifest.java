package io.github.lazybear8372.zoltraak;

import java.io.IOException;
import java.io.StringWriter;
import java.nio.file.Path;
import java.util.zip.ZipFile;
import javax.xml.stream.XMLOutputFactory;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamWriter;
import soot.jimple.infoflow.android.axml.AXmlAttribute;
import soot.jimple.infoflow.android.axml.AXmlDocument;
import soot.jimple.infoflow.android.axml.AXmlHandler;
import soot.jimple.infoflow.android.axml.AXmlNode;
import soot.jimple.infoflow.android.axml.AXmlTypes;
import soot.jimple.infoflow.android.axml.parsers.AXML20Parser;

public final class ApkManifest {
	private ApkManifest() {
	}

	static AXmlDocument read(Path apk) throws IOException {
		try (var archive = new ZipFile(apk.toFile())) {
			var manifest = archive.getEntry("AndroidManifest.xml");
			if (manifest == null) {
				throw new IOException("AndroidManifest.xml is missing.");
			}
			try (var input = archive.getInputStream(manifest)) {
				var parser = new AXML20Parser();
				parser.parseFile(input.readAllBytes());
				var document = parser.getDocument();
				var root = document.getRootNode();
				if (root == null || !"manifest".equals(root.getTag())) {
					throw new IOException("Expected a manifest root element.");
				}
				return document;
			}
		} catch (IOException | RuntimeException failure) {
			throw new IOException("Could not read the Android manifest in " + apk + ": " + failure.getMessage(), failure);
		}
	}

	public static String readXml(Path apk) throws IOException {
		var document = read(apk);
		var xml = new StringWriter();
		var factory = XMLOutputFactory.newDefaultFactory();
		factory.setProperty(XMLOutputFactory.IS_REPAIRING_NAMESPACES, true);
		try {
			var writer = factory.createXMLStreamWriter(xml);
			try {
				for (var namespace : document.getNamespaces()) {
					if (namespace.getPrefix() != null && !namespace.getPrefix().isEmpty()) {
						writer.setPrefix(namespace.getPrefix(), namespace.getUri());
					}
				}
				writer.setPrefix("android", AXmlHandler.ANDROID_NAMESPACE);
				writeNode(writer, document.getRootNode(), 0);
				writer.writeEndDocument();
			} finally {
				writer.close();
			}
		} catch (XMLStreamException failure) {
			throw new IOException("Could not render AndroidManifest.xml.", failure);
		}
		return xml.toString();
	}

	private static void writeNode(XMLStreamWriter writer, AXmlNode node, int depth) throws XMLStreamException {
		String namespace = node.getNamespace();
		if (namespace == null || namespace.isEmpty()) {
			writer.writeStartElement(node.getTag());
		} else {
			writer.writeStartElement(namespace, node.getTag());
		}
		for (var attribute : node.getAttributes().values()) {
			var attributeNamespace = attribute.getNamespace();
			String value = attributeValue(attribute);
			if (attributeNamespace == null || attributeNamespace.isEmpty()) {
				writer.writeAttribute(attribute.getName(), value);
			} else {
				writer.writeAttribute(attributeNamespace, attribute.getName(), value);
			}
		}
		String text = node.getText();
		if (text != null) {
			writer.writeCharacters(text);
		}
		var children = node.getChildren();
		for (var child : children) {
			if (text == null) {
				writer.writeCharacters("\n" + "\t".repeat(depth + 1));
			}
			writeNode(writer, child, depth + 1);
		}
		if (text == null && !children.isEmpty()) {
			writer.writeCharacters("\n" + "\t".repeat(depth));
		}
		writer.writeEndElement();
	}

	private static String attributeValue(AXmlAttribute<?> attribute) {
		Object value = attribute.getValue();
		if (value instanceof Integer number) {
			return switch (attribute.getAttributeType()) {
				case AXmlTypes.TYPE_REFERENCE -> "@0x%08x".formatted(number);
				case AXmlTypes.TYPE_INT_HEX -> "0x%x".formatted(number);
				default -> number.toString();
			};
		}
		return String.valueOf(value);
	}
}
