package io.github.lazybear8372.zoltraak.identifier;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.lazybear8372.zoltraak.agentcommon.JadxReviewTools.MethodLookupEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.function.Consumer;

/** Incremental diagnostics survive a later API failure without recording method bodies or credentials. */
public final class IdentifierLookupLog {
	private static final ObjectMapper JSON = new ObjectMapper();
	private final Path file;
	private final String model;
	private final int batch;
	private final Consumer<Path> register;
	private boolean registered;
	private boolean loggingFailed;
	private int lookupCount;
	private int failedLookups;

	public IdentifierLookupLog(Path file, String model, int batch, Consumer<Path> register) {
		this.file = file;
		this.model = model;
		this.batch = batch;
		this.register = register;
		write("batch_started", null, null, null, null, null);
	}

	public void lookup(MethodLookupEvent event) {
		if (event.event().equals("lookup_started")) lookupCount++;
		if (event.event().equals("lookup_finished") && event.error()) failedLookups++;
		write(event.event(), event.originalClassName(), event.signature(), event.error(), event.returnedCharacters(), event.detail());
		if (event.event().equals("lookup_finished")) {
			System.out.printf("[Identifier %s, batch %d] JADX %s -> %s%n", model, batch,
				JSON.valueToTree(String.valueOf(event.originalClassName()) + "#" + event.signature()),
				JSON.valueToTree(event.detail()));
		}
	}

	public void finish(boolean successful) {
		write(successful ? "batch_completed" : "batch_failed", null, null, null, null, null);
		System.out.printf("[Identifier %s, batch %d] %s; JADX lookups: %d (%d failed)%n", model, batch,
			successful ? "completed" : "failed", lookupCount, failedLookups);
	}

	public void formatRetry(int retry, int limit, String reason) {
		write("format_retry", null, null, null, null, "Retry " + retry + "/" + limit + ": " + reason);
		System.err.printf("[Identifier %s, batch %d] JSON validation failed; retry %d/%d: %s%n", model, batch,
			retry, limit, reason);
	}

	private void write(String event, String owner, String signature, Boolean error, Integer returnedCharacters, String detail) {
		if (file == null || loggingFailed) return;
		try {
			Files.createDirectories(file.toAbsolutePath().getParent());
			Files.writeString(file, JSON.writeValueAsString(new Entry(Instant.now().toString(), model, batch, event,
				owner, signature, error, returnedCharacters, detail, lookupCount, failedLookups)) + "\n",
				StandardOpenOption.CREATE, StandardOpenOption.APPEND);
			if (!registered) {
				register.accept(file);
				registered = true;
				System.out.println("Identifier lookup log: " + file);
			}
		} catch (IOException | RuntimeException failure) {
			loggingFailed = true;
			System.err.println("Could not save Identifier lookup log " + file + ": " + failure.getClass().getSimpleName());
		}
	}

	private record Entry(String timestamp, String model, int batch, String event, String originalClassName,
		String signature, Boolean error, Integer returnedCharacters, String detail, int lookupCount, int failedLookups) { }
}
