import { Hono } from "hono";

const routes = new Hono();

routes.get("/api/hello", (c) => c.json({ message: "Hello from FTW Server!" }));

export { routes };
