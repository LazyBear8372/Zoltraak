package io.github.lazybear8372.zoltraak.identifier;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.lazybear8372.zoltraak.identifier.IdentifierPrompt.Candidate;
import io.github.lazybear8372.zoltraak.identifier.SourceSinkIdentifier.BatchResponse;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.Collectors;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.TransformerException;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import org.w3c.dom.Element;
import soot.jimple.infoflow.android.source.parsers.xml.XMLSourceSinkParser;
import soot.jimple.infoflow.sourcesSinks.definitions.ISourceSinkDefinitionProvider;

public final class FlowDroidSourceSinkXml {
	private static final int RETURN = -1;
	private static final int MAX_PARAMETER_INDEX = 128;
	private static final ObjectMapper JSON = new ObjectMapper()
		.enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);

	private FlowDroidSourceSinkXml() {
	}

	static void validate(BatchResponse batch, int batchNumber) {
		parseBatch(batch, batchNumber);
	}

	public static Optional<ISourceSinkDefinitionProvider> export(Path output, List<BatchResponse> batches) throws IOException {
		List<MethodDefinition> methods = new ArrayList<>();
		for (int index = 0; index < batches.size(); index++) {
			int batchNumber = index + 1;
			try {
				methods.addAll(parseBatch(batches.get(index), batchNumber));
			} catch (IllegalArgumentException failure) {
				throw new SourceSinkIdentifier.BatchFailure(batchNumber, batches.get(index).text(), failure);
			}
		}
		if (methods.isEmpty()) {
			return Optional.empty();
		}

		byte[] xml = toXml(methods);
		var definitions = XMLSourceSinkParser.fromStream(new ByteArrayInputStream(xml));
		Path directory = output.toAbsolutePath().getParent();
		Files.createDirectories(directory);
		Path temporary = Files.createTempFile(directory, ".sources-sinks-", ".tmp");
		try {
			Files.write(temporary, xml);
			Files.move(temporary, output, StandardCopyOption.ATOMIC_MOVE);
		} finally {
			Files.deleteIfExists(temporary);
		}
		return Optional.of(definitions);
	}

	private static List<MethodDefinition> parseBatch(BatchResponse batch, int batchNumber) {
		if (batch.text() == null || batch.text().isBlank()) {
			throw new IllegalArgumentException("Identifier returned no JSON text.");
		}
		JsonNode results;
		try {
			results = JSON.readTree(batch.text()).path("results");
		} catch (JsonProcessingException failure) {
			throw new IllegalArgumentException("JSON parsing failed at line " + failure.getLocation().getLineNr()
				+ ", column " + failure.getLocation().getColumnNr() + ": " + failure.getOriginalMessage(), failure);
		}
		if (!results.isArray()) {
			throw new IllegalArgumentException("Expected a results array.");
		}

		Map<Integer, Candidate> remaining = new TreeMap<>();
		for (Candidate candidate : batch.prompt().candidates()) {
			remaining.put(candidate.candidateId(), candidate);
		}
		Map<Integer, MethodDefinition> methods = new TreeMap<>();
		for (JsonNode result : results) {
			int id = requiredInt(result.path("candidateId"), "candidateId");
			Candidate candidate = remaining.remove(id);
			if (candidate == null) {
				throw new IllegalArgumentException("Unexpected or duplicate candidateId " + id + ".");
			}
			JsonNode positions = result.path("positions");
			if (!positions.isArray()) {
				throw new IllegalArgumentException("Expected a positions array for candidate " + id + ".");
			}
			if (!positions.isEmpty()) {
				parseMethod(candidate, positions, batchNumber).ifPresent(method -> methods.put(id, method));
			}
		}
		if (!remaining.isEmpty()) {
			throw new IllegalArgumentException("Missing candidate IDs " + remaining.keySet() + ".");
		}
		return List.copyOf(methods.values());
	}

	private static Optional<MethodDefinition> parseMethod(Candidate candidate, JsonNode positions, int batchNumber) {
		MethodTypeDesc descriptor = MethodTypeDesc.ofDescriptor(candidate.method().descriptor());
		Map<Integer, EnumSet<Role>> parameters = new TreeMap<>();
		EnumSet<Role> returnRoles = EnumSet.noneOf(Role.class);
		boolean callback = candidate.callType().equals("callback");
		for (JsonNode position : positions) {
			Role role = switch (position.path("role").asText()) {
				case "source" -> Role.SOURCE;
				case "sink" -> Role.SINK;
				default -> throw new IllegalArgumentException("Invalid role for candidate " + candidate.candidateId() + ".");
			};
			int index = positionIndex(position, descriptor, candidate.candidateId());
			if (callback && index != RETURN && role == Role.SINK) {
				System.err.printf("Skipped callback parameter sink in Identifier batch %d for candidate %d (parameter %d).%n",
					batchNumber, candidate.candidateId(), index);
				continue;
			}
			if (callback && index == RETURN && role == Role.SOURCE) {
				throw new IllegalArgumentException("Unsupported callback position for candidate " + candidate.candidateId()
					+ ". Expected a parameter source or return sink.");
			}
			if (index == RETURN) {
				returnRoles.add(role);
			} else {
				parameters.computeIfAbsent(index, ignored -> EnumSet.noneOf(Role.class)).add(role);
			}
		}
		if (parameters.isEmpty() && returnRoles.isEmpty()) {
			return Optional.empty();
		}
		String parameterTypes = descriptor.parameterList().stream()
			.map(FlowDroidSourceSinkXml::javaType)
			.collect(Collectors.joining(","));
		String owner = javaType(ClassDesc.ofDescriptor(candidate.method().owner()));
		String signature = "<%s: %s %s(%s)>".formatted(owner, javaType(descriptor.returnType()),
			candidate.method().name(), parameterTypes);
		return Optional.of(new MethodDefinition(signature, candidate.callType(), parameters, returnRoles));
	}

	private static int positionIndex(JsonNode position, MethodTypeDesc descriptor, int id) {
		return switch (position.path("target").asText()) {
			case "parameter" -> {
				int index = requiredInt(position.path("parameterIndex"), "parameterIndex for candidate " + id);
				if (index < 0 || index > MAX_PARAMETER_INDEX || index >= descriptor.parameterCount()) {
					throw new IllegalArgumentException("Invalid parameterIndex " + index + " for candidate " + id + ".");
				}
				yield index;
			}
			case "return" -> {
				if (position.has("parameterIndex") || descriptor.returnType().descriptorString().equals("V")) {
					throw new IllegalArgumentException("Invalid return position for candidate " + id + ".");
				}
				yield RETURN;
			}
			default -> throw new IllegalArgumentException("Invalid target for candidate " + id + ".");
		};
	}

	private static int requiredInt(JsonNode value, String field) {
		if (!value.isIntegralNumber() || !value.canConvertToInt()) {
			throw new IllegalArgumentException("Expected an integer " + field + ".");
		}
		return value.intValue();
	}

	private static String javaType(ClassDesc type) {
		if (type.isArray()) {
			return javaType(type.componentType()) + "[]";
		}
		if (type.isPrimitive()) {
			return type.displayName();
		}
		String descriptor = type.descriptorString();
		return descriptor.substring(1, descriptor.length() - 1).replace('/', '.');
	}

	private static byte[] toXml(List<MethodDefinition> methods) throws IOException {
		try (var output = new ByteArrayOutputStream()) {
			var document = DocumentBuilderFactory.newDefaultInstance().newDocumentBuilder().newDocument();
			Element root = document.createElement("sinkSources");
			document.appendChild(root);
			Element category = append(root, "category");
			category.setAttribute("id", "IDENTIFIER");
			for (MethodDefinition method : methods) {
				writeMethod(category, method);
			}
			var transformer = TransformerFactory.newDefaultInstance().newTransformer();
			transformer.setOutputProperty(OutputKeys.INDENT, "yes");
			transformer.transform(new DOMSource(document), new StreamResult(output));
			return output.toByteArray();
		} catch (ParserConfigurationException | TransformerException failure) {
			throw new IOException("Could not write FlowDroid source and sink XML.", failure);
		}
	}

	private static void writeMethod(Element category, MethodDefinition definition) {
		EnumSet<Role> returnRoles = definition.returnRoles();
		if (!definition.parameters().isEmpty() || returnRoles.contains(Role.SOURCE)) {
			Element method = appendMethod(category, definition.signature(), definition.callType());
			if (returnRoles.contains(Role.SOURCE)) {
				writeAccessPath(append(method, "return"), true, false);
			}
			for (var position : definition.parameters().entrySet()) {
				Element parameter = append(method, "param");
				parameter.setAttribute("index", position.getKey().toString());
				writeAccessPath(parameter, position.getValue().contains(Role.SOURCE),
					position.getValue().contains(Role.SINK));
			}
		}
		if (returnRoles.contains(Role.SINK)) {
			Element method = appendMethod(category, definition.signature(), "return");
			writeAccessPath(append(method, "return"), false, true);
		}
	}

	private static Element appendMethod(Element category, String signature, String callType) {
		Element method = append(category, "method");
		method.setAttribute("signature", signature);
		method.setAttribute("callType", callType);
		return method;
	}

	private static void writeAccessPath(Element position, boolean source, boolean sink) {
		Element accessPath = append(position, "accessPath");
		accessPath.setAttribute("isSource", Boolean.toString(source));
		accessPath.setAttribute("isSink", Boolean.toString(sink));
	}

	private static Element append(Element parent, String name) {
		Element child = parent.getOwnerDocument().createElement(name);
		parent.appendChild(child);
		return child;
	}

	private enum Role {
		SOURCE, SINK
	}

	private record MethodDefinition(String signature, String callType, Map<Integer, EnumSet<Role>> parameters,
		EnumSet<Role> returnRoles) {
	}
}
