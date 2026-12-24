package io.github.lazybear8372.zoltraak.mapping;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.lazybear8372.zoltraak.agentcommon.ReviewPrompt;
import io.github.lazybear8372.zoltraak.flowdroid.TaintPaths;
import io.github.lazybear8372.zoltraak.flowdroid.TaintPaths.Endpoint;
import io.github.lazybear8372.zoltraak.flowdroid.TaintPaths.PathStep;
import io.github.lazybear8372.zoltraak.flowdroid.TaintPaths.TaintFlow;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

public final class MethodReviewGroupsTest {
	private MethodReviewGroupsTest() { }

	public static void main(String[] args) throws Exception {
		var flows = List.of(flow("one", "a", "b", "c", "a", "b"), flow("two", "c", "b", "a"),
			flow("subset", "b", "c"), flow("other", "a", "b", "d"), flow("shared", "b"),
			flow("disjoint", "x"), flow("missing", (String) null), flow("empty"));
		var groups = MethodReviewGroups.collect(flows);
		check(groups.size() == 5, "Equal sets and subsets must merge; unknown and empty paths must stay isolated.");
		check(groups.getFirst().originalFlows.equals(List.of(1, 2, 3, 5)), "Subset ownership must be deterministic.");
		var numbers = groups.stream().flatMap(group -> group.originalFlows.stream()).sorted().toList();
		check(numbers.equals(List.of(1, 2, 3, 4, 5, 6, 7, 8)), "Every original flow must be retained exactly once.");
		check(MethodReviewGroups.collect(List.of()).isEmpty(), "Empty input must produce no reviews.");
		Path fixture = Files.createTempDirectory("method-groups-");
		try {
			Files.writeString(fixture.resolve("mapping.json"), "{\"classes\":[]}");
			var report = JavaMethodSlices.map(Path.of("missing.apk"), Path.of("test.taint-paths.json"),
				new TaintPaths("missing.apk", "test", "test.xml", flows), new JadxMethodIndex(fixture));
			var first = report.flows().getFirst();
			check(first.slices().size() == 3 && first.slices().stream().allMatch(slice -> slice.steps().isEmpty()),
				"Methods must be provided once, without a representative Jimple path.");
			check(first.sourceSinkPairs().size() == 4, "Absorbed source-sink pairs must survive mapping.");
			var messages = ReviewPrompt.flowMessages(first);
			var end = new ObjectMapper().readTree(messages.getLast());
			check(end.path("sourceSinkPairs").size() == 4 && !end.has("source"), "Prompt must contain all pairs.");
			check(end.path("sourceSinkPairs").get(2).path("originalFlowNumbers").get(0).asInt() == 3,
				"Prompt must retain original taint report references.");
			var json = new ObjectMapper();
			check(json.readValue(json.writeValueAsString(report), JavaMethodSlices.Report.class).equals(report),
				"Grouped reports must round trip.");
			var repeated = JavaMethodSlices.map(Path.of("missing.apk"), Path.of("test.taint-paths.json"),
				new TaintPaths("missing.apk", "test", "test.xml", List.of(flow("same", "a", "b"), flow("same", "b", "a"))),
				new JadxMethodIndex(fixture));
			check(repeated.flows().size() == 1 && repeated.flows().getFirst().sourceSinkPairs().size() == 1
				&& repeated.flows().getFirst().sourceSinkPairs().getFirst().originalFlowNumbers().equals(List.of(1, 2)),
				"An identical endpoint pair must retain all of its original flow references.");
		} finally {
			Files.deleteIfExists(fixture.resolve("mapping.json"));
			Files.delete(fixture);
		}
		if (args.length > 0) realReport(Path.of(args[0]));
		System.out.println("MethodReviewGroupsTest passed");
	}

	private static TaintFlow flow(String site, String... methods) {
		var path = new ArrayList<PathStep>();
		for (String method : methods) path.add(new PathStep(method == null ? null : "<example.Api: void " + method + "()>", site));
		return new TaintFlow(new Endpoint("source", new PathStep("caller", "source-" + site)),
			new Endpoint("sink", new PathStep("caller", "sink-" + site)), path);
	}

	private static void realReport(Path input) throws Exception {
		var json = new ObjectMapper();
		var flows = new ArrayList<TaintFlow>();
		// Keep only method membership to measure grouping without retaining gigabytes of statements.
		try (var parser = json.getFactory().createParser(input.toFile())) {
			while (parser.nextToken() != null) {
				if (!"flows".equals(parser.currentName())) continue;
				parser.nextToken();
				while (parser.nextToken() == com.fasterxml.jackson.core.JsonToken.START_OBJECT) {
					var flow = json.readValue(parser, TaintFlow.class);
					var methods = flow.path().stream().map(PathStep::methodSignature).distinct()
						.map(signature -> new PathStep(signature, "")).toList();
					flows.add(new TaintFlow(null, null, methods));
				}
				break;
			}
		}
		System.out.println("Original flows: " + flows.size() + "; method groups: " + MethodReviewGroups.collect(flows).size());
	}

	private static void check(boolean value, String message) {
		if (!value) throw new AssertionError(message);
	}
}
