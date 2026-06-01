import winston from "winston";
import DailyRotateFile from "winston-daily-rotate-file";
import { env } from "./env.js";
import fs from "node:fs";

const isVercel = process.env.VERCEL === "1";
const useFileTransports = !isVercel;

if (useFileTransports && !fs.existsSync(env.LOGS_DIR)) {
  fs.mkdirSync(env.LOGS_DIR, { recursive: true });
}

const { combine, timestamp, json, printf } = winston.format;

const consoleFormat = printf(({ level, message }) => {
  return `[${level.toUpperCase()}] ${message}`;
});

const transports: winston.transport[] = [];

if (useFileTransports) {
  transports.push(
    new DailyRotateFile({
      filename: "ftw-server-%DATE%.log",
      dirname: env.LOGS_DIR,
      datePattern: "YYYY-MM-DD",
      zippedArchive: true,
      maxSize: "20m",
      maxFiles: "14d",
      level: env.LOG_LEVEL,
    }),
    new DailyRotateFile({
      filename: "ftw-server-error-%DATE%.log",
      dirname: env.LOGS_DIR,
      datePattern: "YYYY-MM-DD",
      zippedArchive: true,
      maxSize: "20m",
      maxFiles: "14d",
      level: "error",
    }),
  );
}

if (env.NODE_ENV !== "production") {
  transports.push(
    new winston.transports.Console({
      format: consoleFormat,
      level: "debug",
    })
  );
} else {
  transports.push(
    new winston.transports.Console({
      format: consoleFormat,
      level: env.LOG_LEVEL,
    })
  );
}

export const logger = winston.createLogger({
  level: env.LOG_LEVEL,
  format: combine(timestamp(), json()),
  transports,
});

export const loggerWithContext = (context: Record<string, unknown>) => {
  return {
    debug: (message: string) => logger.debug(message, context),
    info: (message: string) => logger.info(message, context),
    warn: (message: string) => logger.warn(message, context),
    error: (message: string) => logger.error(message, context),
  };
};
