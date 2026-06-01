import { Hono } from "hono";
import { landing } from "./landing.js";

const routes = new Hono();

routes.route("/", landing);

routes.get("/api/hello", (c) => c.json({ message: "Hello from FTW Server!" }));

export { routes };
