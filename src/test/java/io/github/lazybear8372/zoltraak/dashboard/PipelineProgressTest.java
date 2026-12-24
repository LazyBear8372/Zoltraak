package io.github.lazybear8372.zoltraak.dashboard;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.lazybear8372.zoltraak.dashboard.PipelineProgress.Role;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Executors;

public final class PipelineProgressTest {
	private PipelineProgressTest() { }

	public static void main(String[] args) throws Exception {
		var progress = new PipelineProgress(List.of(Path.of("one.apk"), Path.of("two.apk")));
		progress.startApk(0, List.of("identifier"), List.of("verifier"), List.of("auditor"));
		var identifier = progress.agents(Role.IDENTIFIER).getFirst();
		identifier.setTotalUnits(743);
		identifier.start("Classifying");
		identifier.completeUnits(20);
		check(progress.awaitChange(-1, 0).agents().getFirst().completedUnits() == 20, "Batch progress was not published.");
		for (int index = 1; index < 37; index++) identifier.completeUnits(20);
		identifier.completeUnits(3);
		identifier.finish(true, "Done");
		var candidateView = progress.awaitChange(-1, 0).agents().getFirst();
		check(candidateView.completedUnits() == 743 && candidateView.totalUnits() == 743,
			"Identifier finish must not count its task as another candidate.");
		var verifier = progress.agents(Role.VERIFIER).getFirst();
		verifier.start("Reviewing");
		verifier.update("Revising");
		verifier.update("Awaiting audit");
		verifier.finish(true, "Done");
		verifier.finish(true, "Done again");
		verifier.start("Next group");
		verifier.finish(false, "Failed");
		var audit = progress.agents(Role.AUDITOR).getFirst();
		audit.start("Auditing");
		audit.update("Awaiting revision");
		audit.finish(true, "Done");
		var views = progress.awaitChange(-1, 0).agents();
		check(views.get(1).completedUnits() == 1 && views.get(1).failedUnits() == 1,
			"Revisions or duplicate finish must not inflate group totals, and failures must be separate.");
		check(views.get(2).completedUnits() == 1 && views.get(2).totalUnits() == null, "Auditor group totals are wrong.");
		var json = new ObjectMapper().valueToTree(progress.awaitChange(-1, 0));
		check(json.at("/agents/0/completedUnits").asInt() == 743 && json.at("/agents/0/totalUnits").asInt() == 743,
			"Dashboard snapshot lost progress fields.");
		progress.startApk(1, List.of("identifier"), List.of("verifier"), List.of("auditor"));
		identifier = progress.agents(Role.IDENTIFIER).getFirst();
		identifier.setTotalUnits(743);
		identifier.start("Classifying");
		identifier.completeUnits(20);
		identifier.finish(false, "Batch 2 failed");
		check(progress.awaitChange(-1, 0).agents().getFirst().completedUnits() == 20, "Failure lost completed candidates.");
		check(progress.awaitChange(-1, 0).agents().get(1).completedUnits() == 0, "New APK retained previous group counts.");
		var concurrent = progress.agents(Role.IDENTIFIER).getFirst();
		try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
			for (int index = 0; index < 100; index++) workers.submit(() -> concurrent.completeUnits(1));
		}
		check(progress.awaitChange(-1, 0).agents().getFirst().completedUnits() == 120, "Concurrent updates were lost.");
		System.out.println("PipelineProgressTest passed");
	}

	private static void check(boolean value, String message) {
		if (!value) throw new AssertionError(message);
	}
}
