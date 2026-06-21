import puppeteer from "puppeteer-core";
import { mkdirSync } from "node:fs";

const CHROME = "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome";
const URL = "http://localhost:3000/";
const DOWNLOAD_DIR = "/tmp/ftw-export";

mkdirSync(DOWNLOAD_DIR, { recursive: true });

const browser = await puppeteer.launch({
  executablePath: CHROME,
  headless: "new",
  args: ["--no-sandbox", "--window-size=1600,1200"],
  defaultViewport: { width: 1600, height: 1200 },
});

const page = await browser.newPage();
page.on("console", (m) => console.log("[page]", m.text()));
page.on("pageerror", (e) => console.log("[pageerror]", e.message));

await page.goto(URL, { waitUntil: "networkidle2", timeout: 60000 });

// Allow Chrome to save downloads to our dir.
const client = await page.target().createCDPSession();
await client.send("Page.setDownloadBehavior", {
  behavior: "allow",
  downloadPath: DOWNLOAD_DIR,
});

// Wait for the editor + export button.
await page.waitForFunction(
  () => [...document.querySelectorAll("button")].some((b) => b.textContent?.includes("Export bundle")),
  { timeout: 30000 },
);

// Give the offscreen canvas + screenshots time to paint/preload.
await new Promise((r) => setTimeout(r, 3000));

console.log("Clicking Export bundle…");
await page.evaluate(() => {
  const btn = [...document.querySelectorAll("button")].find((b) =>
    b.textContent?.includes("Export bundle"),
  );
  btn?.click();
});

// Wait until a .zip lands and is no longer a .crdownload temp.
const { readdirSync } = await import("node:fs");
const deadline = Date.now() + 90000;
let zip = null;
while (Date.now() < deadline) {
  const files = readdirSync(DOWNLOAD_DIR);
  const done = files.find((f) => f.endsWith(".zip"));
  const pending = files.find((f) => f.endsWith(".crdownload"));
  if (done && !pending) {
    zip = done;
    break;
  }
  await new Promise((r) => setTimeout(r, 1000));
}

await browser.close();

if (!zip) {
  console.error("No zip produced");
  process.exit(1);
}
console.log("ZIP:", `${DOWNLOAD_DIR}/${zip}`);
