package io.github.lazybear8372.zoltraak;

import com.anthropic.errors.AnthropicServiceException;
import com.google.genai.errors.ApiException;
import com.openai.errors.OpenAIServiceException;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

/** Process-wide pacing and bounded 429 retries for every model HTTP request. */
public final class ApiRequests {
	private static final int DEFAULT_RPM = 20;
	private static final int MAX_RETRIES = 3;
	private static volatile ApiRequests shared = new ApiRequests(DEFAULT_RPM);
	private final long intervalNanos;
	private long nextStartNanos;

	private ApiRequests(int rpm) {
		intervalNanos = (TimeUnit.MINUTES.toNanos(1) + rpm - 1) / rpm;
		nextStartNanos = System.nanoTime();
	}

	public static void configure(Map<?, ?> yaml) {
		Object value = yaml.get("apiRequestsPerMinute");
		int rpm = DEFAULT_RPM;
		if (value != null) {
			if (!(value instanceof Number number) || number.longValue() != number.doubleValue()
				|| number.longValue() < 1 || number.longValue() > 60000) {
				throw new IllegalArgumentException("apiRequestsPerMinute must be an integer between 1 and 60000.");
			}
			rpm = number.intValue();
		}
		shared = new ApiRequests(rpm);
	}

	public static <T> T call(Request<T> request) throws IOException {
		return shared.execute(request);
	}

	private <T> T execute(Request<T> request) throws IOException {
		for (int retry = 0;; retry++) {
			awaitTurn();
			try {
				return request.run();
			} catch (IOException | RuntimeException failure) {
				if (status(failure) != 429 || retry == MAX_RETRIES) throw failure;
				long delay = retryAfterMillis(failure);
				if (delay < 0) {
					long base = 10000L << retry;
					delay = base + ThreadLocalRandom.current().nextLong(base / 2 + 1);
				}
				if (delay > TimeUnit.DAYS.toMillis(7)) throw failure;
				defer(delay);
			}
		}
	}

	private synchronized void awaitTurn() throws IOException {
		while (true) {
			long now = System.nanoTime();
			long remaining = nextStartNanos - now;
			if (remaining <= 0) {
				nextStartNanos = now + intervalNanos;
				return;
			}
			try {
				TimeUnit.NANOSECONDS.timedWait(this, remaining);
			} catch (InterruptedException interrupted) {
				Thread.currentThread().interrupt();
				throw new RequestException(RequestException.Kind.INTERRUPTED, "Interrupted while waiting to send an API request.", interrupted);
			}
		}
	}

	private synchronized void defer(long delayMillis) {
		long delayNanos = TimeUnit.MILLISECONDS.toNanos(delayMillis);
		long candidate = System.nanoTime() + delayNanos;
		if (candidate - nextStartNanos > 0) nextStartNanos = candidate;
	}

	private static int status(Throwable failure) {
		for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
			if (cause instanceof RequestException request && request.httpStatus() != null) return request.httpStatus();
			if (cause instanceof OpenAIServiceException openai) return openai.statusCode();
			if (cause instanceof AnthropicServiceException anthropic) return anthropic.statusCode();
			if (cause instanceof ApiException gemini) return gemini.code();
		}
		return -1;
	}

	private static long retryAfterMillis(Throwable failure) {
		for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
			String header = null;
			if (cause instanceof RequestException request) {
				header = request.details().get("retryAfter");
				if (header == null) header = request.details().get("retry_after_seconds");
			}
			if (cause instanceof OpenAIServiceException openai) {
				header = openai.headers().map(headers -> first(headers.values("retry-after"))).orElse(null);
			}
			if (cause instanceof AnthropicServiceException anthropic) header = first(anthropic.headers().values("retry-after"));
			if (header != null) {
				try {
					return Math.multiplyExact(Math.max(0, Long.parseLong(header.strip())), 1000);
				} catch (NumberFormatException | ArithmeticException ignored) {
					try {
						return Math.max(0, Duration.between(Instant.now(), ZonedDateTime.parse(header, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant()).toMillis());
					} catch (DateTimeParseException invalid) {
						return -1;
					}
				}
			}
		}
		return -1;
	}

	private static String first(List<String> values) {
		return values.isEmpty() ? null : values.getFirst();
	}

	@FunctionalInterface
	public interface Request<T> {
		T run() throws IOException;
	}
}
