package io.github.lazybear8372.zoltraak.dashboard;

import io.github.lazybear8372.zoltraak.agentcommon.AndroidDevices.DeviceStatus;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

public final class PipelineProgress {
	public enum Phase {
		PREPARATION, IDENTIFICATION, FLOWDROID, MAPPING, VERIFICATION, AUDIT_REPORTS
	}

	public enum Role {
		IDENTIFIER, VERIFIER, AUDITOR
	}

	enum Status {
		WAITING, RUNNING, COMPLETED, FAILED, SKIPPED
	}

	private final List<String> apks;
	private final long startedAt = System.currentTimeMillis();
	private final Map<Phase, Stage> stages = new EnumMap<>(Phase.class);
	private final Map<Role, List<Agent>> agents = new EnumMap<>(Role.class);
	private final Map<Route, Handoff> handoffs = new LinkedHashMap<>();
	private final List<Artifact> artifacts = new ArrayList<>();
	private List<DeviceStatus> devices = List.of();
	private Path artifactRoot;
	private int apkIndex = -1;
	private Status status = Status.RUNNING;
	private Status apkStatus = Status.WAITING;
	private long endedAt;
	private long revision;

	public PipelineProgress(List<Path> apks) {
		this.apks = apks.stream().map(path -> path.getFileName().toString()).toList();
		for (Phase phase : Phase.values()) {
			stages.put(phase, new Stage(phase));
		}
	}

	public synchronized void startApk(int index, List<String> identifiers, List<String> verifiers, List<String> auditors) {
		apkIndex = index;
		apkStatus = Status.RUNNING;
		stages.replaceAll((phase, previous) -> new Stage(phase));
		agents.put(Role.IDENTIFIER, createAgents(Role.IDENTIFIER, identifiers));
		agents.put(Role.VERIFIER, createAgents(Role.VERIFIER, verifiers));
		agents.put(Role.AUDITOR, createAgents(Role.AUDITOR, auditors));
		handoffs.clear();
		changed();
	}

	public synchronized void finishApk(boolean failed) {
		apkStatus = failed ? Status.FAILED : Status.COMPLETED;
		changed();
	}

	public synchronized void finishRun(boolean failed) {
		if (apkStatus == Status.RUNNING) {
			finishApk(failed);
		}
		status = failed ? Status.FAILED : Status.COMPLETED;
		endedAt = System.currentTimeMillis();
		changed();
	}

	public synchronized Stage stage(Phase phase) {
		return stages.get(phase);
	}

	public synchronized List<Agent> agents(Role role) {
		return agents.getOrDefault(role, List.of());
	}

	public synchronized void updateDevices(List<DeviceStatus> statuses) {
		devices = List.copyOf(statuses);
		changed();
	}

	public synchronized Handoff handoff(String from, String to) {
		var route = new Route(from, to);
		var handoff = handoffs.computeIfAbsent(route, ignored -> new Handoff());
		handoff.total++;
		handoff.active++;
		changed();
		return handoff;
	}

	public void setArtifactRoot(Path directory) throws IOException {
		Path root = directory.toRealPath();
		synchronized (this) {
			artifactRoot = root;
		}
	}

	public void recordArtifact(Phase phase, Path output) {
		Path path;
		try {
			path = output.toRealPath();
		} catch (IOException unavailable) {
			return;
		}
		synchronized (this) {
			if (apkIndex < 0 || artifactRoot == null || !path.startsWith(artifactRoot)) {
				return;
			}
			var view = new ArtifactView(artifacts.size() + 1, apkIndex + 1, apks.get(apkIndex), phase,
				output.getFileName().toString());
			artifacts.add(new Artifact(path, view));
			changed();
		}
	}

	synchronized Artifact artifact(int id) {
		return id > 0 && id <= artifacts.size() ? artifacts.get(id - 1) : null;
	}

	synchronized boolean hasArtifacts() {
		return !artifacts.isEmpty();
	}

	synchronized Snapshot awaitChange(long previous, long timeoutMillis) throws InterruptedException {
		long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
		while (previous == revision) {
			long remaining = deadline - System.nanoTime();
			if (remaining <= 0) {
				return null;
			}
			TimeUnit.NANOSECONDS.timedWait(this, remaining);
		}
		var stageViews = stages.values().stream().map(Stage::view).toList();
		var agentViews = agents.values().stream().flatMap(List::stream).map(Agent::view).toList();
		var handoffViews = handoffs.entrySet().stream().map(entry -> {
			var route = entry.getKey();
			var handoff = entry.getValue();
			return new HandoffView(route.from(), route.to(), handoff.total, handoff.active);
		}).toList();
		var artifactViews = artifacts.stream().map(Artifact::view).toList();
		return new Snapshot(revision, status, apkIndex < 0 ? null : apks.get(apkIndex), apkIndex + 1,
			apks.size(), startedAt, endedAt, stageViews, agentViews, handoffViews, artifactViews, devices);
	}

	private List<Agent> createAgents(Role role, List<String> models) {
		List<Agent> result = new ArrayList<>(models.size());
		for (int index = 0; index < models.size(); index++) {
			result.add(new Agent(role, index + 1, models.get(index)));
		}
		return List.copyOf(result);
	}

	private void changed() {
		revision++;
		notifyAll();
	}

	public final class Stage {
		private final Phase phase;
		private int queued;
		private int active;
		private int completed;
		private int failed;
		private boolean sealed;

		private Stage(Phase phase) {
			this.phase = phase;
		}

		public Work queue() {
			synchronized (PipelineProgress.this) {
				queued++;
				changed();
				return new Work();
			}
		}

		public <T> T track(IoOperation<T> operation) throws IOException {
			try (var work = queue()) {
				work.start();
				T result = operation.run();
				work.finish(false);
				return result;
			}
		}

		public void seal() {
			synchronized (PipelineProgress.this) {
				sealed = true;
				changed();
			}
		}

		private StageView view() {
			boolean terminal = apkStatus == Status.FAILED || apkStatus == Status.COMPLETED || status != Status.RUNNING;
			Status state;
			if (apkIndex < 0 && phase == Phase.PREPARATION) {
				state = status;
			} else if (!terminal && active > 0) {
				state = Status.RUNNING;
			} else if (terminal || sealed && queued == 0) {
				state = failed > 0 ? Status.FAILED : completed > 0 ? Status.COMPLETED : Status.SKIPPED;
			} else {
				state = Status.WAITING;
			}
			return new StageView(phase, state, terminal ? 0 : queued, terminal ? 0 : active, completed, failed);
		}

		public final class Work implements AutoCloseable {
			private boolean started;
			private boolean finished;

			public void start() {
				synchronized (PipelineProgress.this) {
					started = true;
					queued--;
					active++;
					changed();
				}
			}

			public void finish(boolean unsuccessful) {
				synchronized (PipelineProgress.this) {
					if (finished) {
						return;
					}
					finished = true;
					if (started) {
						active--;
					} else {
						queued--;
					}
					if (unsuccessful) {
						failed++;
					} else {
						completed++;
					}
					changed();
				}
			}

			@Override
			public void close() {
				finish(true);
			}
		}
	}

	public final class Agent {
		private final Role role;
		private final int number;
		private final String model;
		private Status status = Status.WAITING;
		private String task = "Waiting for work";
		private long startedAt;
		private long endedAt;
		private int completedUnits;
		private int failedUnits;
		private Integer totalUnits;

		private Agent(Role role, int number, String model) {
			this.role = role;
			this.number = number;
			this.model = model;
		}

		public String nodeId() {
			return role.name() + "-" + number;
		}

		public void setTotalUnits(int total) {
			synchronized (PipelineProgress.this) {
				if (total < 0) throw new IllegalArgumentException("Total units must not be negative.");
				totalUnits = total;
				changed();
			}
		}

		public void completeUnits(int count) {
			synchronized (PipelineProgress.this) {
				if (count < 0) throw new IllegalArgumentException("Completed units must not be negative.");
				completedUnits += count;
				changed();
			}
		}

		public void start(String activity) {
			synchronized (PipelineProgress.this) {
				status = Status.RUNNING;
				startedAt = System.currentTimeMillis();
				endedAt = 0;
				update(activity);
			}
		}

		public void update(String activity) {
			synchronized (PipelineProgress.this) {
				task = activity;
				changed();
			}
		}

		public void finish(boolean successful, String activity) {
			synchronized (PipelineProgress.this) {
				if (status == Status.RUNNING && role != Role.IDENTIFIER) {
					if (successful) completedUnits++;
					else failedUnits++;
				}
				status = successful ? Status.COMPLETED : Status.FAILED;
				endedAt = System.currentTimeMillis();
				update(activity);
			}
		}

		private AgentView view() {
			if (status == Status.WAITING && apkStatus != Status.RUNNING) {
				return new AgentView(nodeId(), role, number, model, Status.SKIPPED, "No work assigned", 0, 0,
					completedUnits, failedUnits, totalUnits);
			}
			return new AgentView(nodeId(), role, number, model, status, task, startedAt, endedAt,
				completedUnits, failedUnits, totalUnits);
		}
	}

	public final class Handoff implements AutoCloseable {
		private int total;
		private int active;

		@Override
		public void close() {
			synchronized (PipelineProgress.this) {
				active--;
				changed();
			}
		}
	}

	private record Route(String from, String to) {
	}

	@FunctionalInterface
	public interface IoOperation<T> {
		T run() throws IOException;
	}

	record Snapshot(long revision, Status status, String apk, int apkNumber, int apkCount,
		long startedAt, long endedAt, List<StageView> stages, List<AgentView> agents, List<HandoffView> handoffs,
		List<ArtifactView> artifacts, List<DeviceStatus> devices) {
	}

	record StageView(Phase phase, Status status, int queued, int active, int completed, int failed) {
	}

	record AgentView(String id, Role role, int number, String model, Status status, String task, long startedAt, long endedAt,
		int completedUnits, int failedUnits, Integer totalUnits) {
	}

	record HandoffView(String from, String to, int total, int active) {
	}

	record Artifact(Path path, ArtifactView view) {
	}

	record ArtifactView(int id, int apkNumber, String apk, Phase phase, String filename) {
	}
}
