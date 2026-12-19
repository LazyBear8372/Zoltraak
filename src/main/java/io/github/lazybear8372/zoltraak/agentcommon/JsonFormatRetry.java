package io.github.lazybear8372.zoltraak.agentcommon;

import java.util.List;

public final class JsonFormatRetry {
	public static final int MAX_RETRIES = 2;
	private static final String INSTRUCTION = """
		The previous response did not meet the required JSON format. Reissue the same assessment as one JSON object
		that follows the output schema and constraints in the system instructions. Do not add prose or a code fence.
		Do not change the assessment merely to fix formatting.
		""";

	private JsonFormatRetry() { }

	public static ReviewPrompt prompt(String systemPrompt) {
		return new ReviewPrompt(systemPrompt, List.of(INSTRUCTION));
	}
}
