const DB_NAME = "safaa-models-db";
const STORE_NAME = "onnx-models";

export const SPLEETER_MODEL_BASE_URL =
  "https://github.com/yshalsager/newtube-musicless/releases/download/musicless-models-v1";

export const SPLEETER_MODEL_FILES = [
  {
    name: "vocals.onnx",
    gzUrl: `${SPLEETER_MODEL_BASE_URL}/vocals.onnx.gz`,
    sha256: "f6fce89a06c9a98846e1b38e45dcd79ade2c256c3ce11119b33474da726be552",
  },
  {
    name: "accompaniment.onnx",
    gzUrl: `${SPLEETER_MODEL_BASE_URL}/accompaniment.onnx.gz`,
    sha256: "5e3f3048bf2936658a9ab3a9742b2e24765a06cc6c6c7de638aa93ea86330a45",
  },
] as const;

function openModelsDb(): Promise<IDBDatabase> {
  return new Promise((resolve, reject) => {
    const req = indexedDB.open(DB_NAME, 1);
    req.onupgradeneeded = () => {
      const db = req.result;
      if (!db.objectStoreNames.contains(STORE_NAME)) {
        db.createObjectStore(STORE_NAME);
      }
    };
    req.onsuccess = () => resolve(req.result);
    req.onerror = () => reject(req.error);
  });
}

async function readModelFromDb(name: string): Promise<Uint8Array | null> {
  const db = await openModelsDb();
  return new Promise((resolve, reject) => {
    const tx = db.transaction(STORE_NAME, "readonly");
    const req = tx.objectStore(STORE_NAME).get(name);
    req.onsuccess = () => {
      const val = req.result;
      resolve(val instanceof Uint8Array ? val : val ? new Uint8Array(val as ArrayBuffer) : null);
    };
    req.onerror = () => reject(req.error);
  });
}

async function writeModelToDb(name: string, bytes: Uint8Array): Promise<void> {
  const db = await openModelsDb();
  return new Promise((resolve, reject) => {
    const tx = db.transaction(STORE_NAME, "readwrite");
    const req = tx.objectStore(STORE_NAME).put(bytes, name);
    req.onsuccess = () => resolve();
    req.onerror = () => reject(req.error);
  });
}

async function sha256Hex(bytes: Uint8Array): Promise<string> {
  const copy = new Uint8Array(bytes.byteLength);
  copy.set(bytes);
  const digest = await crypto.subtle.digest("SHA-256", copy.buffer);
  return Array.from(new Uint8Array(digest))
    .map((b) => b.toString(16).padStart(2, "0"))
    .join("");
}

async function gunzipBytes(compressed: Uint8Array): Promise<Uint8Array> {
  if (typeof DecompressionStream === "undefined") {
    throw new Error("المتصفح لا يدعم فك ضغط النموذج");
  }
  const copy = new Uint8Array(compressed.byteLength);
  copy.set(compressed);
  const ds = new DecompressionStream("gzip");
  const stream = new Response(copy).body!.pipeThrough(ds);
  const buffer = await new Response(stream).arrayBuffer();
  return new Uint8Array(buffer);
}

export async function areSpleeterModelsReady(): Promise<boolean> {
  try {
    for (const file of SPLEETER_MODEL_FILES) {
      const cached = await readModelFromDb(file.name);
      if (!cached || cached.byteLength < 1000000) {
        return false;
      }
    }
    return true;
  } catch {
    return false;
  }
}

export async function loadCachedSpleeterModels(): Promise<{
  vocals: Uint8Array;
  accompaniment: Uint8Array;
} | null> {
  const vocals = await readModelFromDb("vocals.onnx");
  const accompaniment = await readModelFromDb("accompaniment.onnx");
  if (!vocals || !accompaniment) return null;
  return { vocals, accompaniment };
}

export async function downloadAndCacheSpleeterModels(
  onProgress: (percent: number) => void,
): Promise<void> {
  for (let idx = 0; idx < SPLEETER_MODEL_FILES.length; idx++) {
    const file = SPLEETER_MODEL_FILES[idx];
    const existing = await readModelFromDb(file.name);
    if (existing && (await sha256Hex(existing)) === file.sha256) {
      onProgress(Math.round(((idx + 1) / SPLEETER_MODEL_FILES.length) * 100));
      continue;
    }

    const resp = await fetch(file.gzUrl);
    if (!resp.ok || !resp.body) {
      throw new Error(`فشل تنزيل ${file.name} (${resp.status})`);
    }
    const contentLength = Number(resp.headers.get("content-length") ?? "0");
    const reader = resp.body.getReader();
    const chunks: Uint8Array[] = [];
    let received = 0;

    while (true) {
      const { done, value } = await reader.read();
      if (done) break;
      if (value) {
        chunks.push(value);
        received += value.byteLength;
        if (contentLength > 0) {
          const basePct = (idx / SPLEETER_MODEL_FILES.length) * 100;
          const filePct = (received / contentLength) * (100 / SPLEETER_MODEL_FILES.length);
          onProgress(Math.min(99, Math.round(basePct + filePct)));
        }
      }
    }

    const gzBuffer = new Uint8Array(received);
    let offset = 0;
    for (const chunk of chunks) {
      gzBuffer.set(chunk, offset);
      offset += chunk.byteLength;
    }

    const rawBytes = await gunzipBytes(gzBuffer);
    const actualHash = await sha256Hex(rawBytes);
    if (actualHash !== file.sha256) {
      throw new Error(`فشل التحقق من سلامة الملف ${file.name}`);
    }
    await writeModelToDb(file.name, rawBytes);
    onProgress(Math.round(((idx + 1) / SPLEETER_MODEL_FILES.length) * 100));
  }
}
