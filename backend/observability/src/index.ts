// Observability — ARCHITECTURE.md §11.
// Structured logger that redacts secrets (§6.1: never log raw secrets).

const SECRET_KEYS = /pin|otp|password|token|secret|cvv|pan|authorization|apikey/i;

export function redact(value: unknown): unknown {
  if (Array.isArray(value)) return value.map(redact);
  if (value && typeof value === "object") {
    return Object.fromEntries(
      Object.entries(value).map(([k, v]) => [k, SECRET_KEYS.test(k) ? "[REDACTED]" : redact(v)]),
    );
  }
  return value;
}

type Level = "debug" | "info" | "warn" | "error";

export function createLogger(service: string) {
  const log = (level: Level, message: string, fields: Record<string, unknown> = {}) =>
    console[level === "debug" ? "log" : level](
      JSON.stringify({ level, service, message, at: new Date().toISOString(), ...(redact(fields) as object) }),
    );
  return {
    debug: (m: string, f?: Record<string, unknown>) => log("debug", m, f),
    info: (m: string, f?: Record<string, unknown>) => log("info", m, f),
    warn: (m: string, f?: Record<string, unknown>) => log("warn", m, f),
    error: (m: string, f?: Record<string, unknown>) => log("error", m, f),
  };
}
