import { logger, env, isDev } from "./src/lib/index.js";
import { app } from "./src/app.js";

const cyan = "\x1b[36m";
const green = "\x1b[32m";
const reset = "\x1b[0m";

if (isDev) {
  console.log(`${cyan}━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━${reset}`);
  console.log(`${green}🚀 Starting FTW Server on port ${env.PORT}${reset}`);
  console.log(`${cyan}━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━${reset}`);
} else {
  logger.info(`Starting server on port ${env.PORT}`);
}

Bun.serve({
  port: env.PORT,
  fetch: app.fetch,
});

if (isDev) {
  console.log(`${green}✅ Server running at http://localhost:${env.PORT}${reset}`);
} else {
  logger.info(`Server running at http://localhost:${env.PORT}`);
}
