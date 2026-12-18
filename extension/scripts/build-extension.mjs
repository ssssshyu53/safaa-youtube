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

// 3. Copy required onnxruntime-web WASM & loader files (JSEP WebGPU+WASM + SIMD WASM only)
const ortSrcDir = path.join(extRoot, "node_modules", "onnxruntime-web", "dist");
const ortDestDir = path.join(distDir, "ort");
fs.mkdirSync(ortDestDir, { recursive: true });
const requiredOrtFiles = [
  "ort-wasm-simd-threaded.jsep.wasm",
  "ort-wasm-simd-threaded.jsep.mjs",
  "ort-wasm-simd-threaded.wasm",
  "ort-wasm-simd-threaded.mjs",
];
for (const file of requiredOrtFiles) {
  const fullSrc = path.join(ortSrcDir, file);
  if (!fs.existsSync(fullSrc)) {
    throw new Error(`Missing required ORT runtime file: ${fullSrc}`);
  }
  fs.copyFileSync(fullSrc, path.join(ortDestDir, file));
}

// 3b. Copy offline Arabic webfont weights (.woff2) for IBM Plex Sans Arabic, Cairo & Tajawal
const fontsDestDir = path.join(distDir, "fonts");
fs.mkdirSync(fontsDestDir, { recursive: true });
const fontSpecs = [
  { pkg: "@fontsource/ibm-plex-sans-arabic", prefix: "ibm-plex-sans-arabic", weights: [400, 600, 700] },
  { pkg: "@fontsource/cairo", prefix: "cairo", weights: [400, 600, 700] },
  { pkg: "@fontsource/tajawal", prefix: "tajawal", weights: [400, 500, 700] },
];
for (const spec of fontSpecs) {
  const srcFiles = path.join(extRoot, "node_modules", spec.pkg, "files");
  for (const subset of ["arabic", "latin"]) {
    for (const weight of spec.weights) {
      const filename = `${spec.prefix}-${subset}-${weight}-normal.woff2`;
      const fullSrc = path.join(srcFiles, filename);
      if (!fs.existsSync(fullSrc)) {
        throw new Error(`Missing required font file: ${fullSrc}`);
      }
      fs.copyFileSync(fullSrc, path.join(fontsDestDir, filename));
    }
  }
}

// 4. Bundle MV3 TypeScript entrypoints with esbuild
const entryPoints = [
  { in: "src/background/service-worker.ts", out: "background/service-worker.js", format: "esm" },
  { in: "src/offscreen/offscreen.ts", out: "offscreen/offscreen.js", format: "esm" },
  { in: "src/offscreen/spleeter-worker.ts", out: "offscreen/spleeter-worker.js", format: "esm" },
  { in: "src/offscreen/vision-worker.ts", out: "offscreen/vision-worker.js", format: "esm" },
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
