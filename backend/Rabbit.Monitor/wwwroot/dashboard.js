"use strict";

const byId = id => document.getElementById(id);
const text = (id, value) => { byId(id).textContent = value ?? "—"; };

function percentage(value) {
  return Number.isFinite(value) ? `${value.toFixed(1)}%` : "—";
}

function bytes(value) {
  if (!Number.isFinite(value)) return "—";
  return `${(value / 1024 ** 3).toFixed(1)} GiB`;
}

function uptime(seconds) {
  if (!Number.isFinite(seconds)) return "—";
  const days = Math.floor(seconds / 86400);
  const hours = Math.floor((seconds % 86400) / 3600);
  const minutes = Math.floor((seconds % 3600) / 60);
  return days > 0 ? `${days}d ${hours}h` : `${hours}h ${minutes}m`;
}

function resource(prefix, percent, used, total) {
  text(`${prefix}Value`, percentage(percent));
  byId(`${prefix}Bar`).style.width = Number.isFinite(percent)
    ? `${Math.min(100, Math.max(0, percent))}%` : "0%";
  if (prefix !== "cpu")
    text(`${prefix}Detail`, Number.isFinite(used) && Number.isFinite(total)
      ? `${bytes(used)} used of ${bytes(total)}` : "Available on Ubuntu");
}

async function refreshStatus() {
  try {
    const response = await fetch("/api/status", { cache: "no-store" });
    if (!response.ok) throw new Error(`HTTP ${response.status}`);
    const data = await response.json();

    text("apiHealth", data.apiHealth);
    text("serviceState", data.serviceState);
    text("serviceDetail", data.serviceSubState
      ? `rabbit-api.service · ${data.serviceSubState}` : "rabbit-api.service");
    text("restartCount", data.restartCount === null ? "—" : String(data.restartCount));
    text("hostUptime", uptime(data.hostUptimeSeconds));
    resource("cpu", data.cpuPercent);
    resource("memory", data.memoryPercent, data.memoryUsedBytes, data.memoryTotalBytes);
    resource("disk", data.diskPercent, data.diskUsedBytes, data.diskTotalBytes);

    text("connectionText", "Monitor connected");
    byId("connectionDot").classList.add("connected");
    text("updated", new Date(data.timestampUtc).toLocaleTimeString("en-AU"));
  } catch {
    text("connectionText", "Monitor unreachable");
    byId("connectionDot").classList.remove("connected");
    text("updated", "—");
  }
}

async function refreshLogs() {
  try {
    const response = await fetch("/api/logs", { cache: "no-store" });
    if (!response.ok) throw new Error(`HTTP ${response.status}`);
    const data = await response.json();
    text("logMessage", data.message || (data.lines.length ? "Most recent entries" : "No entries found"));
    // Never interpret journal content as HTML.
    text("logLines", data.lines.length ? data.lines.join("\n") : "No log entries to display.");
  } catch {
    text("logMessage", "Unable to retrieve journal entries.");
    text("logLines", "");
  }
}

byId("refreshLogs").addEventListener("click", refreshLogs);
refreshStatus();
refreshLogs();
setInterval(refreshStatus, 5000);
setInterval(refreshLogs, 15000);
