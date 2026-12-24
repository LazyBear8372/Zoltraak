const lanes = [
  { phase: "PREPARATION", label: "APK preparation" },
  { role: "IDENTIFIER", label: "Identifiers" },
  { phase: "FLOWDROID", label: "FlowDroid" },
  { phase: "MAPPING", label: "JADX mapping" },
  { role: "VERIFIER", label: "Verifiers" },
  { role: "AUDITOR", label: "Auditors" },
  { phase: "AUDIT_REPORTS", label: "Reports" },
];

const statuses = {
  WAITING: "Waiting",
  RUNNING: "Running",
  COMPLETED: "Completed",
  FAILED: "Failed",
  SKIPPED: "Skipped",
  CONNECTED: "Connected",
  OFFLINE: "Offline",
  UNAUTHORIZED: "Unauthorized",
  DISCONNECTED: "Disconnected",
  UNKNOWN: "Unknown",
};

const roles = { IDENTIFIER: "Identifier", VERIFIER: "Verifier", AUDITOR: "Auditor" };
const deviceActivities = { IDLE: "Idle", INSTALLING: "Installing APK", IN_USE: "In use" };
const artifactPhases = {
  IDENTIFICATION: "Identification",
  FLOWDROID: "FlowDroid",
  MAPPING: "JADX mapping",
  VERIFICATION: "Verification",
  AUDIT_REPORTS: "Reports",
};

function element(tag, text = "", className = "") {
  const node = document.createElement(tag);
  node.textContent = text;
  node.className = className;
  return node;
}

function setStatus(node, status, label = statuses[status]) {
  node.dataset.status = status;
  if (node.textContent !== label) {
    node.textContent = label;
  }
}

function setElapsed(node, startedAt, endedAt, now) {
  if (!startedAt) {
    node.removeAttribute("datetime");
    node.textContent = "—";
    return;
  }
  const seconds = Math.max(0, Math.floor(((endedAt || now) - startedAt) / 1000));
  const hours = Math.floor(seconds / 3600);
  const minutes = Math.floor(seconds / 60) % 60;
  const parts = hours ? [hours, minutes, seconds % 60] : [minutes, seconds % 60];
  node.dateTime = `PT${seconds}S`;
  const label = parts.map((part) => String(part).padStart(2, "0")).join(":");
  if (node.textContent !== label) {
    node.textContent = label;
  }
}

const graph = document.querySelector("#pipeline-graph");
const graphLanes = document.querySelector("#pipeline-lanes");
const deviceLegend = document.querySelector("#legend-device");
const edges = document.querySelector("#pipeline-edges");
const paths = document.querySelector("#pipeline-paths");
const handoffs = document.querySelector("#pipeline-handoffs");
const svgNamespace = "http://www.w3.org/2000/svg";
const graphNodes = new Map();
let drawFrame;

const connection = document.querySelector("#connection");
const pipelineHeading = document.querySelector("#pipeline-heading");
const apkName = document.querySelector("#apk-name");
const apkPosition = document.querySelector("#apk-position");
const runStatus = document.querySelector("#run-status");
const runElapsed = document.querySelector("#run-elapsed");
const artifactsPanel = document.querySelector("#artifacts");
const artifactsEmpty = document.querySelector("#artifacts-empty");
const artifactGroups = new Map();
const details = document.querySelector("#node-details");
const detailTitle = document.querySelector("#node-detail-title");
const detailStatusLabel = document.querySelector("#node-detail-status-label");
const detailStatus = document.querySelector("#node-detail-status");
const detailModel = document.querySelector("#node-detail-model");
const detailTask = document.querySelector("#node-detail-task");
const detailProgress = document.querySelector("#node-detail-progress");
const detailElapsed = document.querySelector("#node-detail-elapsed");
const detailWork = document.querySelector("#node-detail-work");
const detailDeviceActivity = document.querySelector("#node-detail-device-activity");
const detailDeviceAgent = document.querySelector("#node-detail-device-agent");
const agentFields = details.querySelectorAll('[data-detail="agent"]');
const stageFields = details.querySelector('[data-detail="stage"]');
const deviceFields = details.querySelectorAll('[data-detail="device"]');
let snapshot;
let renderedApk;
let renderedDevices;
let selectedNodeId;
let renderedArtifactCount = 0;

function taskCounts(stage, includeEmpty = false) {
  return Object.entries({
    running: stage?.active ?? 0,
    queued: stage?.queued ?? 0,
    completed: stage?.completed ?? 0,
    failed: stage?.failed ?? 0,
  }).filter(([, count]) => includeEmpty || count > 0).map(([name, count]) => `${count} ${name}`).join(" · ");
}

function agentProgress(agent) {
  const completed = (agent.completedUnits ?? 0).toLocaleString();
  const unit = agent.role === "IDENTIFIER" ? "candidates" : "review groups";
  const total = agent.totalUnits == null ? "" : ` / ${agent.totalUnits.toLocaleString()}`;
  const failed = agent.failedUnits ? ` · ${agent.failedUnits.toLocaleString()} failed` : "";
  return `${completed}${total} ${unit} completed${failed}`;
}

function graphNode(id, label, kind, role) {
  const node = element("button", "", "pipeline-node");
  const title = element("strong", label);
  const badge = element("span", "", "badge with-dot");
  const task = element("span", "", "node-task");
  const progress = kind === "agent" ? element("span", "", "node-progress") : undefined;
  title.id = `node-label-${id}`;
  badge.id = `node-status-${id}`;
  task.id = `node-task-${id}`;
  node.type = "button";
  node.dataset.node = id;
  node.setAttribute("aria-haspopup", "dialog");
  node.setAttribute("aria-labelledby", title.id);
  node.setAttribute("aria-describedby", `${badge.id} ${task.id}`);
  node.append(title, badge, task);
  if (progress) {
    progress.id = `node-progress-${id}`;
    node.append(progress);
    node.setAttribute("aria-describedby", `${badge.id} ${task.id} ${progress.id}`);
  }
  node.addEventListener("click", () => {
    selectedNodeId = id;
    renderDetails();
    details.showModal();
  });
  graphNodes.set(id, { node, label, kind, role, badge, task, progress });
  const item = element("li");
  item.append(node);
  return item;
}

function buildGraph(devices) {
  graphNodes.clear();
  const columns = [];
  let reviewStart;
  let reviewColumns = 0;
  for (const lane of lanes) {
    const column = element("div", "", "pipeline-lane");
    const list = element("ul", "", "pipeline-nodes");
    list.setAttribute("aria-label", lane.label);
    if (lane.role) {
      const agents = snapshot?.agents.filter((agent) => agent.role === lane.role) ?? [];
      if (!agents.length) {
        continue;
      }
      if (lane.role === "VERIFIER" || lane.role === "AUDITOR") {
        reviewStart ??= columns.length + 1;
        reviewColumns++;
      }
      list.classList.add("pipeline-agents");
      column.append(element("h3", lane.label, "lane-title"));
      for (const agent of agents) {
        list.append(graphNode(agent.id, `${roles[agent.role]} ${agent.number}`, "agent", agent.role));
      }
    } else {
      list.append(graphNode(lane.phase, lane.label, "stage"));
    }
    column.append(list);
    columns.push(column);
  }
  if (devices.size) {
    const deviceNodes = element("ul", "", "pipeline-nodes pipeline-device-nodes");
    deviceNodes.setAttribute("aria-label", "Devices");
    const reportsIndex = columns.length - 1;
    deviceNodes.style.gridColumn = `${reviewStart ?? reportsIndex} / span ${Math.max(reviewColumns, 1)}`;
    for (const id of devices.keys()) {
      deviceNodes.append(graphNode(id, id.replace(/^device-/, "Device "), "device"));
    }
    columns.splice(reportsIndex, 0, deviceNodes);
  }
  deviceLegend.hidden = !devices.size;
  graphLanes.classList.toggle("has-devices", Boolean(devices.size));
  graphLanes.replaceChildren(...columns);
}

function deviceAgentLabel(agentId) {
  return graphNodes.get(agentId?.toUpperCase())?.label ?? agentId;
}

function renderGraph() {
  const apkNumber = snapshot?.apkNumber ?? 0;
  const devices = new Map(snapshot?.devices?.map((device) => [device.id, device]));
  const deviceIds = [...devices.keys()].join(",");
  if (renderedApk !== apkNumber || renderedDevices !== deviceIds) {
    const focusedNodeId = document.activeElement?.dataset.node;
    renderedApk = apkNumber;
    renderedDevices = deviceIds;
    buildGraph(devices);
    if (details.open) {
      details.close();
    } else if (focusedNodeId) {
      focusNode(focusedNodeId);
    }
  }
  const stages = new Map(snapshot?.stages.map((stage) => [stage.phase, stage]));
  const agents = new Map(snapshot?.agents.map((agent) => [agent.id, agent]));
  for (const [id, item] of graphNodes) {
    let status;
    let task;
    if (item.kind === "device") {
      item.data = devices.get(id);
      status = item.data.connection;
      const agent = deviceAgentLabel(item.data.agentId);
      const activity = deviceActivities[item.data.activity];
      task = agent ? `${activity} · ${agent}` : activity;
    } else {
      item.data = item.kind === "agent" ? agents.get(id) : stages.get(id);
      status = item.data?.status ?? "WAITING";
      task = item.kind === "agent" ? item.data.task : taskCounts(item.data);
    }
    item.node.dataset.status = status;
    setStatus(item.badge, status);
    if (item.task.textContent !== task) {
      item.task.textContent = task;
    }
    if (item.progress) {
      const progress = agentProgress(item.data);
      if (item.progress.textContent !== progress) item.progress.textContent = progress;
    }
  }
  scheduleEdges();
}

function edgePath(source, target, bounds, vertical, reverse) {
  const side = reverse ? -1 : 1;
  const offset = reverse ? .78 : .5;
  if (vertical) {
    const fromX = source.left - bounds.left + source.width * offset;
    const fromY = (reverse ? source.top : source.bottom) - bounds.top + 2 * side;
    const toX = target.left - bounds.left + target.width * offset;
    const toY = (reverse ? target.bottom : target.top) - bounds.top - 3 * side;
    const midY = (fromY + toY) / 2;
    return `M ${fromX} ${fromY} C ${fromX} ${midY}, ${toX} ${midY}, ${toX} ${toY}`;
  }
  const fromX = (reverse ? source.left : source.right) - bounds.left + 2 * side;
  const fromY = source.top - bounds.top + source.height * offset;
  const toX = (reverse ? target.right : target.left) - bounds.left - 3 * side;
  const toY = target.top - bounds.top + target.height * offset;
  const midX = (fromX + toX) / 2;
  return `M ${fromX} ${fromY} C ${midX} ${fromY}, ${midX} ${toY}, ${toX} ${toY}`;
}

function deviceEdgePath(source, target, bounds, vertical, auditor) {
  const fromX = source.left - bounds.left + source.width / 2;
  const fromY = source.bottom - bounds.top + 2;
  const toX = target.left - bounds.left + target.width / 2;
  const toY = target.top - bounds.top - 3;
  const rail = vertical ? (fromX < bounds.width / 2 ? 6 : bounds.width - 6)
    : (auditor ? source.right - bounds.left + 8 : source.left - bounds.left - 8);
  return `M ${fromX} ${fromY} V ${fromY + 4} H ${rail} V ${toY - 4} H ${toX} V ${toY}`;
}

function drawEdges() {
  const bounds = edges.getBoundingClientRect();
  const vertical = getComputedStyle(graphLanes).flexDirection === "column";
  const rectangles = new Map([...graphNodes].map(([id, { node }]) => [id, node.getBoundingClientRect()]));
  const lines = [];
  const descriptions = [];
  function addEdge(from, to, kind, state, geometry, description) {
    const path = document.createElementNS(svgNamespace, "path");
    path.setAttribute("d", geometry);
    path.setAttribute("marker-end", `url(#arrow-${kind})`);
    path.setAttribute("class", `handoff-line ${kind}`);
    path.dataset.from = from;
    path.dataset.to = to;
    path.dataset.state = state;
    const title = document.createElementNS(svgNamespace, "title");
    title.textContent = description;
    path.append(title);
    lines.push(path);
    descriptions.push(element("li", description));
  }
  for (const handoff of snapshot.handoffs ?? []) {
    const source = graphNodes.get(handoff.from);
    const target = graphNodes.get(handoff.to);
    if (!source || !target) {
      continue;
    }
    const reverse = source.role === "AUDITOR" && target.role === "VERIFIER";
    const state = handoff.active ? "live" : "past";
    const kind = reverse ? "revision" : state;
    const description = `${source.label} → ${target.label} · ${handoff.total} ${reverse ? "revision" : "transfer"}${handoff.total === 1 ? "" : "s"}`
      + (handoff.active ? ` · ${handoff.active} active` : "");
    addEdge(handoff.from, handoff.to, kind, state,
      edgePath(rectangles.get(handoff.from), rectangles.get(handoff.to), bounds, vertical, reverse), description);
  }
  for (const device of snapshot.devices ?? []) {
    const ownerId = device.agentId?.toUpperCase();
    const owner = graphNodes.get(ownerId);
    const target = graphNodes.get(device.id);
    if (device.activity !== "IN_USE" || !owner || !target) {
      continue;
    }
    addEdge(ownerId, device.id, "device", "live",
      deviceEdgePath(rectangles.get(ownerId), rectangles.get(device.id), bounds, vertical, owner.role === "AUDITOR"),
      `${owner.label} is using ${target.label}`);
  }
  paths.replaceChildren(...lines);
  handoffs.replaceChildren(...descriptions);
  handoffs.hidden = !descriptions.length;
}

function scheduleEdges() {
  if (!drawFrame && snapshot) {
    drawFrame = requestAnimationFrame(() => {
      drawFrame = undefined;
      drawEdges();
    });
  }
}

function renderDetails() {
  const { label, kind, data } = graphNodes.get(selectedNodeId);
  detailTitle.textContent = label;
  detailStatusLabel.textContent = kind === "device" ? "Connection" : "Status";
  setStatus(detailStatus, kind === "device" ? data.connection : data?.status ?? "WAITING");
  for (const field of agentFields) {
    field.hidden = kind !== "agent";
  }
  for (const field of deviceFields) {
    field.hidden = kind !== "device";
  }
  stageFields.hidden = kind !== "stage";
  if (kind === "agent") {
    detailModel.textContent = data.model || "—";
    detailProgress.textContent = agentProgress(data);
    if (detailTask.textContent !== data.task) {
      detailTask.textContent = data.task;
    }
    setElapsed(detailElapsed, data.startedAt, data.endedAt, Date.now());
  } else if (kind === "device") {
    detailDeviceActivity.textContent = deviceActivities[data.activity];
    const agent = deviceAgentLabel(data.agentId) ?? "—";
    if (detailDeviceAgent.textContent !== agent) {
      detailDeviceAgent.textContent = agent;
    }
  } else {
    detailWork.textContent = taskCounts(data, true);
  }
}

function focusNode(id) {
  const target = graphNodes.get(id)?.node ?? pipelineHeading;
  target.focus({ preventScroll: true });
}

function renderArtifacts() {
  const artifacts = snapshot.artifacts ?? [];
  artifactsEmpty.hidden = artifacts.length > 0;
  if (!artifacts.length && snapshot.status !== "RUNNING") {
    artifactsEmpty.textContent = "No artifacts generated.";
  }
  for (const artifact of artifacts.slice(renderedArtifactCount)) {
    let list = artifactGroups.get(artifact.apkNumber);
    if (!list) {
      const group = element("div", "", "artifact-group");
      const title = element("h3", artifact.apk);
      title.id = `artifact-apk-${artifact.apkNumber}`;
      list = element("ul", "", "artifact-list");
      list.setAttribute("aria-labelledby", title.id);
      group.append(title, list);
      artifactsPanel.append(group);
      artifactGroups.set(artifact.apkNumber, list);
    }
    const filename = artifact.filename;
    const extension = filename.slice(filename.lastIndexOf(".") + 1).toUpperCase();
    const link = element("a", "", "artifact-link");
    link.href = `/artifacts/${artifact.id}`;
    link.target = "_blank";
    link.rel = "noopener";
    link.title = "Open in a new tab";
    const format = element("span", extension, "artifact-format");
    format.setAttribute("aria-hidden", "true");
    const name = element("span", filename, "artifact-name");
    const phase = element("span", artifactPhases[artifact.phase] ?? artifact.phase, "artifact-phase");
    const arrow = element("span", "↗", "artifact-arrow");
    arrow.setAttribute("aria-hidden", "true");
    link.append(format, name, phase, arrow);
    const item = element("li");
    item.append(link);
    list.append(item);
  }
  renderedArtifactCount = artifacts.length;
}

document.querySelector("#node-detail-close").addEventListener("click", () => details.close());
details.addEventListener("close", () => {
  focusNode(selectedNodeId);
  selectedNodeId = undefined;
});

function updateTimers() {
  if (!snapshot) {
    return;
  }
  const now = Date.now();
  setElapsed(runElapsed, snapshot.startedAt, snapshot.endedAt, now);
  const selected = graphNodes.get(selectedNodeId);
  if (details.open && selected?.kind === "agent") {
    setElapsed(detailElapsed, selected.data.startedAt, selected.data.endedAt, now);
  }
}

const clock = setInterval(updateTimers, 1000);
new ResizeObserver(scheduleEdges).observe(graph);
const events = new EventSource("/events");
events.onopen = () => setStatus(connection, "COMPLETED", "Live connection");
events.onerror = () => setStatus(connection, "WAITING", "Reconnecting…");
events.onmessage = (event) => {
  snapshot = JSON.parse(event.data);
  apkName.textContent = snapshot.apk || (snapshot.status === "FAILED" ? "Run setup failed" : "Preparing run");
  apkPosition.hidden = !snapshot.apkNumber;
  apkPosition.textContent = `APK ${snapshot.apkNumber} of ${snapshot.apkCount}`;
  setStatus(runStatus, snapshot.status, snapshot.status === "RUNNING" ? "In progress" : statuses[snapshot.status]);
  renderGraph();
  renderArtifacts();
  if (details.open) {
    renderDetails();
  }
  updateTimers();
  if (snapshot.status !== "RUNNING") {
    events.close();
    clearInterval(clock);
    setStatus(connection, "WAITING", "Run ended");
  }
};

renderGraph();
