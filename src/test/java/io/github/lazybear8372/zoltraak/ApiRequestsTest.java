package io.github.lazybear8372.zoltraak;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public final class ApiRequestsTest {
	private ApiRequestsTest() { }

	public static void main(String[] args) throws Exception {
		for (Object invalid : List.of(0, -1, 1.5, "20", 60001)) {
			try {
				ApiRequests.configure(Map.of("apiRequestsPerMinute", invalid));
				throw new AssertionError("Invalid request rate accepted: " + invalid);
			} catch (IllegalArgumentException expected) { }
		}
		ApiRequests.configure(Map.of("apiRequestsPerMinute", 1200));
		var starts = Collections.synchronizedList(new ArrayList<Long>());
		var gate = new CountDownLatch(1);
		try (var workers = Executors.newFixedThreadPool(6)) {
			var futures = new ArrayList<java.util.concurrent.Future<?>>();
			for (int i = 0; i < 6; i++) {
				futures.add(workers.submit(() -> {
					gate.await();
					return ApiRequests.call(() -> { starts.add(System.nanoTime()); return null; });
				}));
			}
			gate.countDown();
			for (var future : futures) future.get(5, TimeUnit.SECONDS);
		}
		starts.sort(Long::compare);
		for (int i = 1; i < starts.size(); i++) {
			check(starts.get(i) - starts.get(i - 1) >= TimeUnit.MILLISECONDS.toNanos(40), "Concurrent calls were not paced.");
		}
		ApiRequests.configure(Map.of("apiRequestsPerMinute", 60000));
		var attempts = new AtomicInteger();
		String result = ApiRequests.call(() -> {
			if (attempts.getAndIncrement() < 2) throw new RequestException(429, "limited", Map.of("retryAfter", "0"));
			return "ok";
		});
		check("ok".equals(result) && attempts.get() == 3, "429 recovery failed.");
		attempts.set(0);
		long before = System.nanoTime();
		ApiRequests.call(() -> {
			if (attempts.getAndIncrement() == 0) throw new RequestException(429, "limited", Map.of("retryAfter", "1"));
			return null;
		});
		check(System.nanoTime() - before >= TimeUnit.MILLISECONDS.toNanos(900), "Retry-After was ignored.");
		attempts.set(0);
		try {
			ApiRequests.call(() -> { attempts.incrementAndGet(); throw new RequestException(429, "limited", Map.of("retryAfter", "0")); });
			throw new AssertionError("Persistent 429 was accepted.");
		} catch (RequestException failure) {
			check(failure.httpStatus() == 429 && attempts.get() == 4, "429 retry limit or error was lost.");
		}
		attempts.set(0);
		try {
			ApiRequests.call(() -> { attempts.incrementAndGet(); throw new RequestException(500, "error"); });
			throw new AssertionError("HTTP 500 was accepted.");
		} catch (RequestException failure) {
			check(attempts.get() == 1, "Non-429 was retried.");
		}
	}

	private static void check(boolean condition, String message) {
		if (!condition) throw new AssertionError(message);
	}
}
