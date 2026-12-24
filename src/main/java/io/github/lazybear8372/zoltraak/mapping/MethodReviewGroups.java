package io.github.lazybear8372.zoltraak.mapping;

import io.github.lazybear8372.zoltraak.flowdroid.TaintPaths.TaintFlow;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Groups review inputs; set inclusion does not establish equivalence of data flows. */
final class MethodReviewGroups {
	private MethodReviewGroups() { }

	static List<Group> collect(List<TaintFlow> flows) {
		var equal = new LinkedHashMap<Set<String>, Group>();
		var isolated = new ArrayList<Group>();
		for (int index = 0; index < flows.size(); index++) {
			var methods = new LinkedHashSet<String>();
			boolean complete = !flows.get(index).path().isEmpty();
			for (var step : flows.get(index).path()) {
				String signature = step.methodSignature();
				if (signature == null || signature.isBlank()) complete = false;
				else methods.add(signature);
			}
			var key = Set.copyOf(methods);
			var group = complete ? equal.computeIfAbsent(key, Group::new) : new Group(key);
			group.originalFlows.add(index + 1);
			if (!complete) isolated.add(group);
		}
		var candidates = new ArrayList<>(equal.values());
		// Stable ties use first occurrence in the original report.
		candidates.sort(Comparator.comparingInt((Group group) -> group.methods.size()).reversed());
		var maximal = new ArrayList<Group>();
		for (var candidate : candidates) {
			if (maximal.stream().noneMatch(group -> group.methods.containsAll(candidate.methods))) maximal.add(candidate);
		}
		for (var candidate : candidates) {
			if (maximal.contains(candidate)) continue;
			// Assign to one smallest containing group, retaining every original flow exactly once.
			var owner = maximal.stream().filter(group -> group.methods.containsAll(candidate.methods))
				.min(Comparator.comparingInt(group -> group.methods.size())).orElseThrow();
			owner.originalFlows.addAll(candidate.originalFlows);
		}
		maximal.addAll(isolated);
		maximal.forEach(group -> group.originalFlows.sort(Integer::compareTo));
		maximal.sort(Comparator.comparingInt(group -> group.originalFlows.getFirst()));
		return List.copyOf(maximal);
	}

	static final class Group {
		final Set<String> methods;
		final List<Integer> originalFlows = new ArrayList<>();

		Group(Set<String> methods) {
			this.methods = methods;
		}
	}
}
