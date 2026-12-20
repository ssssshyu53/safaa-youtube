import * as esbuild from "esbuild";
import crypto from "node:crypto";
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import zlib from "node:zlib";

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const extRoot = path.resolve(__dirname, "..");
const distDir = path.join(extRoot, "dist");
const publicDir = path.join(extRoot, "public");
const modelCacheDir = path.join(extRoot, ".model-cache");

const SPLEETER_BASE_URL =
  "https://github.com/yshalsager/newtube-musicless/releases/download/musicless-models-v1";

const SPLEETER_FILES = [
  {
    gzName: "vocals.onnx.gz",
    sha256: "f6fce89a06c9a98846e1b38e45dcd79ade2c256c3ce11119b33474da726be552",
  },
  {
    gzName: "accompaniment.onnx.gz",
    sha256: "5e3f3048bf2936658a9ab3a9742b2e24765a06cc6c6c7de638aa93ea86330a45",
  },
];

function verifyGzModel(filePath, expectedSha256) {
  if (!fs.existsSync(filePath)) return false;
  const gz = fs.readFileSync(filePath);
  if (gz.byteLength < 1_000_000) return false;
  const raw = zlib.gunzipSync(gz);
  const actual = crypto.createHash("sha256").update(raw).digest("hex");
  return actual === expectedSha256;
}

async function ensureCachedSpleeterGzFiles() {
  fs.mkdirSync(modelCacheDir, { recursive: true });
  const modelsDestDir = path.join(distDir, "models");
  fs.mkdirSync(modelsDestDir, { recursive: true });

  for (const spec of SPLEETER_FILES) {
    const cachedPath = path.join(modelCacheDir, spec.gzName);
    if (!verifyGzModel(cachedPath, spec.sha256)) {
      const url = `${SPLEETER_BASE_URL}/${spec.gzName}`;
      console.log(`Downloading ${spec.gzName} into local build cache...`);
      const resp = await fetch(url, { redirect: "follow" });
      if (!resp.ok) {
        throw new Error(`Failed downloading ${spec.gzName}: HTTP ${resp.status}`);
      }
      const buf = Buffer.from(await resp.arrayBuffer());
      const tmpPath = `${cachedPath}.tmp`;
      fs.writeFileSync(tmpPath, buf);
      if (!verifyGzModel(tmpPath, spec.sha256)) {
        fs.unlinkSync(tmpPath);
        throw new Error(`SHA-256 verification failed for ${spec.gzName}`);
      }
      fs.renameSync(tmpPath, cachedPath);
    }
    const destPath = path.join(modelsDestDir, spec.gzName);
    fs.copyFileSync(cachedPath, destPath);
    const szMb = (fs.statSync(destPath).size / (1024 * 1024)).toFixed(1);
    console.log(`Bundled ${spec.gzName} (${szMb} MB, SHA-256 verified)`);
  }
}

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

// 1. Copy public static assets (manifest, locales, icons, bundled visual ONNX models, html, css, DNR rules)
copyRecursive(publicDir, distDir);
for (const modelName of ["yunet.onnx", "nudenet_320n.onnx", "genderage.onnx"]) {
  const modelDest = path.join(distDir, "models", modelName);
  if (!fs.existsSync(modelDest)) {
    throw new Error(`Missing required ONNX model asset: ${modelDest}`);
  }
}

// 2. Pre-bundle verified Spleeter audio separation models (.onnx.gz) for instant 0ms offline startup
await ensureCachedSpleeterGzFiles();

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

// 3b. Copy offline Arabic webfont weights (.woff2) for IBM Plex Sans Arabic (400/500/600/700), Cairo & Tajawal
const fontsDestDir = path.join(distDir, "fonts");
fs.mkdirSync(fontsDestDir, { recursive: true });
const fontSpecs = [
  { pkg: "@fontsource/ibm-plex-sans-arabic", prefix: "ibm-plex-sans-arabic", weights: [400, 500, 600, 700] },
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

console.log("Built Safaa Chrome Extension v1.3.0 into", distDir);
