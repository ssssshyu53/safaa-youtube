import * as esbuild from "esbuild";
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const extRoot = path.resolve(__dirname, "..");
const repoRoot = path.resolve(extRoot, "..");
const distDir = path.join(extRoot, "dist");
const publicDir = path.join(extRoot, "public");

function copyRecursive(src, dest) {
  if (!fs.existsSync(src)) return;
  const stat = fs.statSync(src);
  if (stat.isDirectory()) {
    fs.mkdirSync(dest, { recursive: true });
    for (const entry of fs.readdirSync(src)) {
      copyRecursive(path.join(src, entry), path.join(dest, entry));
    }
  } else {
    fs.mkdirSync(path.dirname(dest), { recursive: true });
    fs.copyFileSync(src, dest);
  }
}

fs.rmSync(distDir, { recursive: true, force: true });
fs.mkdirSync(distDir, { recursive: true });

// 1. Copy public static assets (manifest, locales, icons, html, css, DNR rules)
copyRecursive(publicDir, distDir);

// 2. Copy shared verified ONNX visual models from Android assets (zero git duplication)
const androidAssets = path.join(repoRoot, "app", "src", "main", "assets");
const modelsDest = path.join(distDir, "models");
fs.mkdirSync(modelsDest, { recursive: true });
for (const modelName of ["nudenet_320n.onnx", "genderage.onnx"]) {
  const srcModel = path.join(androidAssets, modelName);
  if (!fs.existsSync(srcModel)) {
    throw new Error(`Missing required ONNX model asset: ${srcModel}`);
  }
  fs.copyFileSync(srcModel, path.join(modelsDest, modelName));
}

// 3. Copy onnxruntime-web WASM & loader files
const ortSrcDir = path.join(extRoot, "node_modules", "onnxruntime-web", "dist");
const ortDestDir = path.join(distDir, "ort");
fs.mkdirSync(ortDestDir, { recursive: true });
for (const file of fs.readdirSync(ortSrcDir)) {
  if (file.startsWith("ort-wasm") && (file.endsWith(".wasm") || file.endsWith(".mjs"))) {
    fs.copyFileSync(path.join(ortSrcDir, file), path.join(ortDestDir, file));
  }
}

// 4. Bundle MV3 TypeScript entrypoints with esbuild
const entryPoints = [
  { in: "src/background/service-worker.ts", out: "background/service-worker.js", format: "esm" },
  { in: "src/offscreen/offscreen.ts", out: "offscreen/offscreen.js", format: "esm" },
  { in: "src/popup/popup.ts", out: "popup/popup.js", format: "esm" },
  { in: "src/sidepanel/sidepanel.ts", out: "sidepanel/sidepanel.js", format: "esm" },
  { in: "src/content/youtube-content.ts", out: "content/youtube-content.js", format: "iife" },
  { in: "src/audio/vocal-worklet.ts", out: "audio/vocal-worklet.js", format: "iife" },
];

for (const ep of entryPoints) {
  await esbuild.build({
    entryPoints: [path.join(extRoot, ep.in)],
    outfile: path.join(distDir, ep.out),
    bundle: true,
    format: ep.format,
    platform: "browser",
    target: ["chrome120"],
    minify: true,
    sourcemap: false,
    logLevel: "warning",
  });
}

console.log("Built Safaa Chrome Extension into", distDir);
