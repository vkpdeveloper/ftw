import { z } from "zod";

const envSchema = z.object({
  NODE_ENV: z
    .enum(["development", "production", "test"])
    .default("development"),
  PORT: z.coerce.number().default(3000),
  LOG_LEVEL: z.enum(["error", "warn", "info", "debug"]).default("info"),
  LOGS_DIR: z.string().default("./logs"),

  GOOGLE_GENERATIVE_AI_API_KEY: z.string().min(1),
  GROQ_API_KEY: z.string().min(1),

  // Read-only token for the private ftw repo; powers the /download APK proxy.
  GITHUB_TOKEN: z.string().optional(),

  // /dashboard. Loose on purpose: a bad value turns the dashboard off
  // (see dashboard/index.ts) instead of failing the whole site at boot.
  DASHBOARD_PASSWORD: z.string().optional(),
  DASHBOARD_SECRET: z.string().optional(),
  // Read-only PostHog personal API key and project id for the dashboard's HogQL queries.
  POSTHOG_PERSONAL_API_KEY: z.string().optional(),
  POSTHOG_PROJECT_ID: z.string().optional(),
});

export type Env = z.infer<typeof envSchema>;

const parsed = envSchema.safeParse(process.env);

if (!parsed.success) {
  console.error("❌ Invalid environment variables:");
  console.error(parsed.error.flatten().fieldErrors);
  process.exit(1);
}

export const env = parsed.data;

export const isDev = env.NODE_ENV === "development";
export const isProd = env.NODE_ENV === "production";
export const isTest = env.NODE_ENV === "test";
