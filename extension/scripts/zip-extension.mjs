import { execFileSync } from "node:child_process";
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const extRoot = path.resolve(__dirname, "..");
const distDir = path.join(extRoot, "dist");
const outZip = path.join(extRoot, "Safaa-Chrome-Extension.zip");

if (!fs.existsSync(path.join(distDir, "manifest.json"))) {
  throw new Error("dist/manifest.json missing — run npm run build first.");
}

if (fs.existsSync(outZip)) {
  fs.unlinkSync(outZip);
}

const pyScript = `
import os, zipfile
dist_dir = r'''${distDir}'''
out_zip = r'''${outZip}'''
with zipfile.ZipFile(out_zip, 'w', zipfile.ZIP_DEFLATED) as zf:
    for root, _, files in os.walk(dist_dir):
        for fn in sorted(files):
            full = os.path.join(root, fn)
            rel = os.path.relpath(full, dist_dir).replace('\\\\', '/')
            zf.write(full, rel)
print(out_zip, os.path.getsize(out_zip))
`;

const pythonCmd = process.platform === "win32" ? "python" : "python3";
const output = execFileSync(pythonCmd, ["-c", pyScript], { encoding: "utf-8" });
console.log(output.trim());
