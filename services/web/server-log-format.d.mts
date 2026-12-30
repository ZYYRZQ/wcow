export interface FormattedError {
  type: string;
  message: string;
  stack: string | null;
}

export interface FormattedLog {
  timestamp: string;
  level: "DEBUG" | "INFO" | "WARN" | "ERROR";
  service: "web";
  message: string;
  error?: FormattedError;
}

export function formatTimestamp(date?: Date): string;

export function formatLog(
  level: string,
  args: unknown[],
  now?: Date,
): FormattedLog;
