package io.github.lazybear8372.zoltraak.verifier;

import io.github.lazybear8372.zoltraak.agentcommon.JsonFormatRetry;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicInteger;

public final class VerifierFormatRetryTest {
	private VerifierFormatRetryTest() { }

	public static void main(String[] args) {
		var flow = new VerifierReport.FlowRef("identifier-1.java-slices.json", 1);
		var agent = new VerifierReport.AgentRef("verifier-1", "test", "model");
		String valid = "{\"verdict\":\"SUPPORTED\",\"summary\":\"ok\",\"evidence\":[],\"limitations\":[]}";
		var calls = new AtomicInteger();
		var alreadyValid = VerifierReport.collect(flow, agent, 1, () -> valid, () -> {
			calls.incrementAndGet();
			return valid;
		});
		check(alreadyValid.status() == VerifierReport.Status.COMPLETED && calls.get() == 0);
		var recovered = VerifierReport.collect(flow, agent, 1, () -> "prose {broken", () -> {
			calls.incrementAndGet();
			return valid;
		});
		check(recovered.status() == VerifierReport.Status.COMPLETED && calls.get() == 1);
		calls.set(0);
		var failed = VerifierReport.collect(flow, agent, 1, () -> "bad0", () -> "bad" + calls.incrementAndGet());
		check(calls.get() == JsonFormatRetry.MAX_RETRIES && failed.status() == VerifierReport.Status.FAILED
			&& ("bad" + calls.get()).equals(failed.error().rawResponse()));
		calls.set(0);
		var requestFailure = VerifierReport.collect(flow, agent, 1, () -> { throw new IOException("failure"); }, () -> {
			calls.incrementAndGet();
			return valid;
		});
		check(requestFailure.error().type() == VerifierReport.FailureType.REQUEST_FAILED && calls.get() == 0);
	}

	private static void check(boolean condition) {
		if (!condition) throw new AssertionError("Unexpected Verifier format retry behavior.");
	}
}
