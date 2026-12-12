package io.github.lazybear8372.zoltraak;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

public final class JsonReports {
	private static final ObjectMapper JSON = new ObjectMapper();

	private JsonReports() {
	}

	public static <T> T read(Path path, Class<T> type) throws IOException {
		T report = JSON.readValue(path.toFile(), type);
		if (report == null) {
			throw new IOException("Expected a JSON report in " + path);
		}
		return report;
	}

	public static void write(Path output, Object report) throws IOException {
		Path temporary = Files.createTempFile(output.toAbsolutePath().getParent(), ".report-", ".tmp");
		try {
			JSON.writerWithDefaultPrettyPrinter().writeValue(temporary.toFile(), report);
			Files.move(temporary, output, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
		} finally {
			Files.deleteIfExists(temporary);
		}
	}
}
