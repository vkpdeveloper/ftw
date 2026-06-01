import { readFile } from "node:fs/promises";
import { Hono } from "hono";
import { requestId } from "hono/request-id";
import { serveStatic } from "hono/serve-static";
import { logger, isProd, env } from "./lib/index.js";
import { cors } from "hono/cors";
import { routes } from "./routes/index.js";

const colors = {
  reset: "\x1b[0m",
  bright: "\x1b[1m",
  red: "\x1b[31m",
  green: "\x1b[32m",
  yellow: "\x1b[33m",
  blue: "\x1b[34m",
  magenta: "\x1b[35m",
  cyan: "\x1b[36m",
  gray: "\x1b[90m",
};

const getStatusColor = (status: number) => {
  if (status >= 500) return colors.red;
  if (status >= 400) return colors.yellow;
  if (status >= 300) return colors.cyan;
  if (status >= 200) return colors.green;
  return colors.gray;
};

const getMethodColor = (method: string) => {
  switch (method) {
    case "GET":
      return colors.green;
    case "POST":
      return colors.cyan;
    case "PUT":
      return colors.yellow;
    case "DELETE":
      return colors.red;
    case "PATCH":
      return colors.magenta;
    default:
      return colors.gray;
  }
};

const getLevelColor = (level: string) => {
  switch (level) {
    case "error":
      return colors.red;
    case "warn":
      return colors.yellow;
    case "info":
      return colors.blue;
    default:
      return colors.gray;
  }
};

export const app = new Hono();

app.use(requestId());

app.use("*", async (c, next) => {
  const start = Date.now();
  const method = c.req.method;
  const path = c.req.path;
  const requestId_ = c.req.header("x-request-id") || c.var.requestId;

  await next();

  const duration = Date.now() - start;
  const status = c.res.status;
  const level = status >= 500 ? "error" : status >= 400 ? "warn" : "info";

  const levelColor = getLevelColor(level);
  const methodColor = getMethodColor(method);
  const statusColor = getStatusColor(status);

  const msg = `${methodColor}${method}${colors.reset} ${path} → ${statusColor}${status}${colors.reset} (${colors.gray}${duration}ms${colors.reset}) [${colors.gray}req-id: ${requestId_}${colors.reset}]`;

  if (isProd) {
    logger[level as "info" | "warn" | "error"](
      `${method} ${path} → ${status} (${duration}ms) [req-id: ${requestId_}]`
    );
  } else {
    console.log(`${levelColor}[${level.toUpperCase()}]${colors.reset} ${msg}`);
  }
});

app.get("/health", (c) => c.json({ status: "ok" }));

app.use(
  "/*",
  serveStatic({
    root: "./public",
    getContent: async (path) => {
      try {
        return await readFile(path);
      } catch {
        return null;
      }
    },
  }),
);

app.route("/", routes);

app.notFound((c) => c.json({ error: "Not Found" }, 404));

app.onError((err, c) => {
  const requestId_ = c.req.header("x-request-id") || c.var.requestId;
  logger.error(`[req-id: ${requestId_}] Unhandled error: ${err.message}`);
  return c.json({ error: "Internal Server Error" }, 500);
});

if (isProd) {
  const signals: ("SIGTERM" | "SIGINT")[] = ["SIGTERM", "SIGINT"];

  signals.forEach((signal) => {
    process.on(signal, () => {
      logger.info(`Received ${signal}, shutting down gracefully...`);
      process.exit(0);
    });
  });
}

export default app;

export type AppType = typeof app;
