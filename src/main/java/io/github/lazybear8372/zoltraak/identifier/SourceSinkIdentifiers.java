package io.github.lazybear8372.zoltraak.identifier;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.snakeyaml.engine.v2.api.Load;
import org.snakeyaml.engine.v2.api.LoadSettings;
import org.snakeyaml.engine.v2.exceptions.YamlEngineException;

public final class SourceSinkIdentifiers implements AutoCloseable {
	private final List<SourceSinkIdentifier> identifiers;
	private final List<IdentifierClient> clients;

	private SourceSinkIdentifiers(List<SourceSinkIdentifier> identifiers, List<IdentifierClient> clients) {
		this.identifiers = identifiers;
		this.clients = clients;
	}

	public static SourceSinkIdentifiers load(Path configuration) throws IOException {
		List<?> entries = readEntries(configuration);
		Map<ClientKey, IdentifierClient> clients = new HashMap<>();
		List<SourceSinkIdentifier> identifiers = new ArrayList<>(entries.size());

		try {
			for (int index = 0; index < entries.size(); index++) {
				String location = "sourceSinkIdentifier.llms[" + index + "]";
				identifiers.add(createIdentifier(entries.get(index), location, clients));
			}
			return new SourceSinkIdentifiers(List.copyOf(identifiers), List.copyOf(clients.values()));
		} catch (RuntimeException failure) {
			for (IdentifierClient client : clients.values()) {
				try {
					client.close();
				} catch (RuntimeException closeFailure) {
					failure.addSuppressed(closeFailure);
				}
			}
			throw failure;
		}
	}

	public List<SourceSinkIdentifier> identifiers() {
		return identifiers;
	}

	@Override
	public void close() {
		clients.forEach(IdentifierClient::close);
	}

	private static List<?> readEntries(Path configuration) throws IOException {
		Load loader = new Load(LoadSettings.builder().setLabel(configuration.toString()).build());
		Object document;
		try (var reader = Files.newBufferedReader(configuration)) {
			document = loader.loadFromReader(reader);
		} catch (YamlEngineException failure) {
			throw new IllegalArgumentException("Invalid YAML in " + configuration);
		}

		if (!(document instanceof Map<?, ?> root)
			|| !(root.get("sourceSinkIdentifier") instanceof Map<?, ?> identifier)
			|| !(identifier.get("llms") instanceof List<?> entries)) {
			throw new IllegalArgumentException("sourceSinkIdentifier.llms must be a YAML list.");
		}
		return entries;
	}

	private static SourceSinkIdentifier createIdentifier(
		Object value,
		String location,
		Map<ClientKey, IdentifierClient> clients
	) {
		if (!(value instanceof Map<?, ?> entry)) {
			throw new IllegalArgumentException(location + " must be a YAML mapping.");
		}

		String provider = requiredText(entry, "provider", location);
		String vulnerabilityType = requiredText(entry, "vulnerabilityType", location);
		String additionalPrompt = optionalText(entry, "additionalPrompt", location);
		String model = requiredText(entry, "model", location);
		String effort = requiredText(entry, "reasoningEffort", location);
		String apiKey = requiredText(entry, "apiKey", location);
		IdentifierClient client = clients.computeIfAbsent(
			new ClientKey(provider, apiKey),
			key -> IdentifierClient.create(key.provider(), key.apiKey(), location)
		);
		if (!client.supportsReasoningEffort(effort)) {
			throw new IllegalArgumentException(location + ".reasoningEffort is unsupported for " + provider + ".");
		}
		return new SourceSinkIdentifier(vulnerabilityType, additionalPrompt, model, effort, client);
	}

	private static String requiredText(Map<?, ?> entry, String name, String location) {
		if (entry.get(name) instanceof String value && !value.isBlank()) {
			return value;
		}
		throw new IllegalArgumentException(location + "." + name + " must be a non-empty string.");
	}

	private static String optionalText(Map<?, ?> entry, String name, String location) {
		Object value = entry.get(name);
		if (value == null) {
			return "";
		}
		if (value instanceof String text) {
			return text;
		}
		throw new IllegalArgumentException(location + "." + name + " must be a string.");
	}

	private record ClientKey(String provider, String apiKey) {
	}
}
