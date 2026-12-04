// Minimal static server for the Tauri dev loop.
//
// Runs on Windows (where the webview is) so `tauri dev` can point at it. Node is
// already present, so this avoids pulling in another toolchain; no dependencies,
// no bundler, and an edit to any file is picked up on refresh.
const http = require("http");
const fs = require("fs");
const path = require("path");

const root = process.argv[2];
const port = Number(process.argv[3] || 5183);

const MIME = {
  ".html": "text/html; charset=utf-8",
  ".js": "text/javascript; charset=utf-8",
  ".css": "text/css; charset=utf-8",
  ".json": "application/json; charset=utf-8",
  ".png": "image/png",
  ".svg": "image/svg+xml",
  ".ico": "image/x-icon",
};

http
  .createServer((req, res) => {
    const urlPath = decodeURIComponent(req.url.split("?")[0]);
    const rel = urlPath === "/" ? "index.html" : urlPath.replace(/^\/+/, "");
    const file = path.join(root, rel);

    // Refuse anything that escapes the root.
    if (!file.startsWith(path.resolve(root))) {
      res.writeHead(403).end("forbidden");
      return;
    }

    fs.readFile(file, (err, body) => {
      if (err) {
        // A missing file is a normal 404; the app shows its own error.
        res.writeHead(404, { "Content-Type": "text/plain" }).end("not found");
        return;
      }
      res.writeHead(200, {
        "Content-Type": MIME[path.extname(file)] || "application/octet-stream",
        // No cache, so a refresh always shows the current file.
        "Cache-Control": "no-store",
      });
      res.end(body);
    });
  })
  .listen(port, "127.0.0.1", () => {
    console.log("serving " + root + " on http://127.0.0.1:" + port);
  });
