package io.github.lazybear8372.zoltraak;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.snakeyaml.engine.v2.api.Load;
import org.snakeyaml.engine.v2.api.LoadSettings;
import org.snakeyaml.engine.v2.exceptions.YamlEngineException;

public final class AgentYaml {
	private AgentYaml() {
	}

	public static Map<?, ?> read(Path configuration) throws IOException {
		Load loader = new Load(LoadSettings.builder().setLabel(configuration.toString()).build());
		try (var reader = Files.newBufferedReader(configuration)) {
			Object document = loader.loadFromReader(reader);
			return document instanceof Map<?, ?> root ? root : Map.of();
		} catch (YamlEngineException failure) {
			throw new IllegalArgumentException("Invalid YAML in " + configuration);
		}
	}

	public static String requiredText(Map<?, ?> entry, String name, String location) {
		if (entry.get(name) instanceof String value && !value.isBlank()) {
			return value;
		}
		throw new IllegalArgumentException(location + "." + name + " must be a non-empty string.");
	}

	public static String optionalText(Map<?, ?> entry, String name, String location) {
		Object value = entry.get(name);
		if (value == null) {
			return "";
		}
		if (value instanceof String text) {
			return text;
		}
		throw new IllegalArgumentException(location + "." + name + " must be a string.");
	}
}
