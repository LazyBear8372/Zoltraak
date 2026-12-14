package io.github.lazybear8372.zoltraak.identifier;

import static io.github.lazybear8372.zoltraak.AgentYaml.optionalText;
import static io.github.lazybear8372.zoltraak.AgentYaml.requiredText;

import io.github.lazybear8372.zoltraak.AgentYaml;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class SourceSinkIdentifiers implements AutoCloseable {
	private final List<SourceSinkIdentifier> identifiers;
	private final List<IdentifierClient> clients;

	private SourceSinkIdentifiers(List<SourceSinkIdentifier> identifiers, List<IdentifierClient> clients) {
		this.identifiers = identifiers;
		this.clients = clients;
	}

	public static SourceSinkIdentifiers load(Path configuration) throws IOException {
		return fromYaml(AgentYaml.read(configuration));
	}

	public static SourceSinkIdentifiers fromYaml(Map<?, ?> root) {
		if (!(root.get("sourceSinkIdentifier") instanceof Map<?, ?> identifier)
			|| !(identifier.get("llms") instanceof List<?> entries)) {
			throw new IllegalArgumentException("sourceSinkIdentifier.llms must be a YAML list.");
		}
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

	private record ClientKey(String provider, String apiKey) {
	}
}
