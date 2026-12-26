// Run with node scripts/check-pairing.mjs. Only synthetic data is used.
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { runInNewContext } from "node:vm";

const html = readFileSync(new URL("../Capture-Setup.html", import.meta.url), "utf8");
const script = id => html.split(`<script id="${id}">`)[1].split("</script>")[0];
const context = { URL };
runInNewContext(script("qr-encoder") + "\n" + script("pairing"), context);
const { pairingPayload, drawCode } = context;
const id = "0123456789abcdef0123456789abcdef";
const dashed = "01234567-89AB-CDEF-0123-456789ABCDEF";
const other = "1".repeat(32);
const key = "ntn_" + "x".repeat(48);
const base = "https://www.notion.so/";

for (const page of [
  id, "  " + dashed + "\n", base + "Team/My-Notes-" + id + "?pvs=4#" + other,
  "https://app.notion.com/" + dashed + "/", "https://demo.notion.site/Notes-" + id,
  "notion://www.notion.so/" + id, base + other + "?v=" + other + "&p=" + id,
]) {
  assert.equal(pairingPayload(page, " " + key + "\n"), "capture:v1:" + id + ":" + key);
}
for (const page of [
  "", id + "0", "Notes-" + id, base + "notes?v=" + id, base + id + "?p=bad",
  base + other + "?p=" + id + "&p=" + other, "https://notion.so.example.org/" + id,
  "https://notion.so@example.org/" + id, "https://example.org/" + id,
]) {
  assert.equal(pairingPayload(page, key), null);
}
for (const token of ["", "ntn_short", key + ":x", "secret_" + "y".repeat(257)]) {
  assert.equal(pairingPayload(id, token), null);
}

// Capture the exact output of the canvas renderer as an 8-bit grayscale raster.
function raster(payload) {
  let pixels;
  const canvas = {
    getContext() {
      pixels = Buffer.alloc(canvas.width * canvas.height);
      return {
        fillRect(x, y, width, height) {
          for (let row = y; row < y + height; row++) {
            const start = row * canvas.width + x;
            pixels.fill(this.fillStyle === "white" ? 255 : 0, start, start + width);
          }
        },
      };
    },
  };
  drawCode(canvas, payload);
  assert.equal(canvas.width, canvas.height);
  assert.ok(pixels.includes(0) && pixels.includes(255));
  return pixels;
}
for (const token of ["ntn_" + "x".repeat(32), key, "secret_" + "x".repeat(256)]) {
  const payload = pairingPayload(id, token);
  const image = raster(payload);
  // Optional independent decoder can read each image from stdin.
  if (process.argv.includes("--rasters")) {
    process.stdout.write(image.length + " " + payload + "\n");
    process.stdout.write(image);
  }
}
if (!process.argv.includes("--rasters")) console.log("Offline pairing checks passed.");
