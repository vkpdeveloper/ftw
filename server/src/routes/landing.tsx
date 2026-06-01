import { Hono } from "hono";
import { Landing } from "../views/landing.js";

const landing = new Hono();

landing.get("/", (c) => c.html(<Landing />));

export { landing };
