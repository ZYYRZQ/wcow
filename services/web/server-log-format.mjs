import { format } from "node:util";

const LEVEL_MAP = {
  debug: "DEBUG",
  info: "INFO",
  log: "INFO",
  warn: "WARN",
  warning: "WARN",
  error: "ERROR",
};

export function formatTimestamp(date = new Date()) {
  const shifted = new Date(date.getTime() + 8 * 60 * 60 * 1000);
  return shifted.toISOString().replace("Z", "+08:00");
}

function normalizeLevel(level) {
  if (typeof level !== "string") {
    return "INFO";
  }
  return LEVEL_MAP[level.toLowerCase()] || "INFO";
}

export function formatLog(level, args, now = new Date()) {
  const values = Array.isArray(args) ? args : [args];
  const payload = {
    timestamp: formatTimestamp(now),
    level: normalizeLevel(level),
    service: "web",
    message: values.length > 0 ? format(...values) : "",
  };
  if (values.length > 0 && values[0] instanceof Error) {
    const error = values[0];
    payload.error = {
      type: error.name || "Error",
      message: error.message || error.name || "Error",
      stack: typeof error.stack === "string" ? error.stack : null,
    };
  }
  return payload;
}
