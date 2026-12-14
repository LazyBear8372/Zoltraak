package io.github.lazybear8372.zoltraak.agentcommon;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.regex.Pattern;

public final class ReviewJson {
	private static final ObjectMapper JSON = new ObjectMapper()
		.enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
	private static final Pattern JSON_BLOCK_START = Pattern.compile("\\A```json[\\t ]*\\R", Pattern.CASE_INSENSITIVE);
	private static final Pattern JSON_BLOCK_END = Pattern.compile("^[\\t ]*`{3,}[\\t ]*$", Pattern.MULTILINE);

	private ReviewJson() {
	}

	public static JsonNode read(String response) throws JsonProcessingException {
		return JSON.readTree(unwrapJsonCodeBlock(response));
	}

	private static String unwrapJsonCodeBlock(String response) {
		String text = response.strip();
		var start = JSON_BLOCK_START.matcher(text);
		if (start.find()) {
			var end = JSON_BLOCK_END.matcher(text);
			if (end.find(start.end()) && end.end() == text.length()) {
				return text.substring(start.end(), end.start());
			}
		}
		return response;
	}
}
