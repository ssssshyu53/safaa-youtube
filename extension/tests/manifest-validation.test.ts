import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { describe, expect, it } from "vitest";

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const extRoot = path.resolve(__dirname, "..");
const distDir = path.join(extRoot, "dist");

function readPngDimensions(filePath: string): { width: number; height: number } {
  const buf = fs.readFileSync(filePath);
  const signature = "89504e470d0a1a0a";
  expect(buf.subarray(0, 8).toString("hex")).toBe(signature);
  const width = buf.readUInt32BE(16);
  const height = buf.readUInt32BE(20);
  return { width, height };
}

describe("Chrome Extension MV3 Build Validation", () => {
  it("contains valid Manifest V3 with existing PNG icons of exact pixel sizes", () => {
    const manifestPath = path.join(distDir, "manifest.json");
    expect(fs.existsSync(manifestPath)).toBe(true);
    const manifest = JSON.parse(fs.readFileSync(manifestPath, "utf-8"));

    expect(manifest.manifest_version).toBe(3);
    expect(manifest.version).toBe("1.3.0");
    expect(manifest.description.length).toBeLessThanOrEqual(132);
    expect(manifest.background.service_worker).toBe("background/service-worker.js");
    expect(fs.existsSync(path.join(distDir, manifest.background.service_worker))).toBe(true);
    expect(fs.existsSync(path.join(distDir, manifest.action.default_popup))).toBe(true);
    expect(fs.existsSync(path.join(distDir, manifest.side_panel.default_path))).toBe(true);
    expect(fs.existsSync(path.join(distDir, "offscreen", "spleeter-worker.js"))).toBe(true);
    expect(fs.existsSync(path.join(distDir, "offscreen", "vision-worker.js"))).toBe(true);

    for (const [sizeStr, relPath] of Object.entries<string>(manifest.icons)) {
      const fullPath = path.join(distDir, relPath);
      expect(fs.existsSync(fullPath)).toBe(true);
      const dims = readPngDimensions(fullPath);
      const expected = Number(sizeStr);
      expect(dims).toEqual({ width: expected, height: expected });
    }
  });

  it("includes bundled ONNX visual shield models, ORT wasm files, and DNR ruleset", () => {
    expect(fs.existsSync(path.join(distDir, "models", "yunet.onnx"))).toBe(true);
    expect(fs.existsSync(path.join(distDir, "models", "nudenet_320n.onnx"))).toBe(true);
    expect(fs.existsSync(path.join(distDir, "models", "genderage.onnx"))).toBe(true);
    expect(fs.existsSync(path.join(distDir, "models", "vocals.onnx.gz"))).toBe(true);
    expect(fs.existsSync(path.join(distDir, "models", "accompaniment.onnx.gz"))).toBe(true);
    expect(fs.existsSync(path.join(distDir, "audio", "vocal-worklet.js"))).toBe(true);
    expect(fs.existsSync(path.join(distDir, "shared", "fonts.css"))).toBe(true);
    expect(
      fs.existsSync(path.join(distDir, "fonts", "ibm-plex-sans-arabic-arabic-400-normal.woff2")),
    ).toBe(true);
    expect(
      fs.existsSync(path.join(distDir, "fonts", "ibm-plex-sans-arabic-arabic-500-normal.woff2")),
    ).toBe(true);
    expect(fs.existsSync(path.join(distDir, "fonts", "cairo-arabic-400-normal.woff2"))).toBe(true);
    expect(fs.existsSync(path.join(distDir, "fonts", "tajawal-arabic-400-normal.woff2"))).toBe(true);
    const rules = JSON.parse(
      fs.readFileSync(path.join(distDir, "rules", "youtube-ads.json"), "utf-8"),
    );
    expect(Array.isArray(rules)).toBe(true);
    expect(rules.length).toBeGreaterThanOrEqual(5);
  });

  it("has zero inline scripts or inline handlers in extension HTML files", () => {
    const htmlFiles = [
      path.join(distDir, "popup", "popup.html"),
      path.join(distDir, "sidepanel", "sidepanel.html"),
      path.join(distDir, "offscreen", "offscreen.html"),
    ];
    for (const file of htmlFiles) {
      const html = fs.readFileSync(file, "utf-8");
      expect(html).not.toMatch(/<script(?![^>]*\bsrc=)[^>]*>/i);
      expect(html).not.toMatch(/\sonclick=/i);
      expect(html).toMatch(/<html[^>]+lang="ar"/i);
    }
  });
});
