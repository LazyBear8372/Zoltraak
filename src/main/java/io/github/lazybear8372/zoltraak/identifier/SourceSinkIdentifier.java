package io.github.lazybear8372.zoltraak.identifier;

public record SourceSinkIdentifier(
	String vulnerabilityType,
	String model,
	String reasoningEffort,
	IdentifierClient client
) {
}
