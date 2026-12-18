/**
 * Compact Base64 Int16 stereo PCM transport for messaging 65,536-frame chunks between
 * `youtube-content.ts` and `offscreen.ts` when Deep AI Spleeter mode is active (~96 dB SNR).
 */
export function encodeStereoInt16Base64(left: Float32Array, right: Float32Array): string {
  const frames = Math.min(left.length, right.length);
  const bytes = new Uint8Array(frames * 4);
  const view = new DataView(bytes.buffer);
  for (let i = 0; i < frames; i++) {
    const l = Math.max(-1, Math.min(1, left[i]));
    const r = Math.max(-1, Math.min(1, right[i]));
    view.setInt16(i * 4, Math.round(l * 32767), true);
    view.setInt16(i * 4 + 2, Math.round(r * 32767), true);
  }
  let bin = "";
  const chunk = 0x8000;
  for (let i = 0; i < bytes.length; i += chunk) {
    bin += String.fromCharCode(...bytes.subarray(i, Math.min(bytes.length, i + chunk)));
  }
  return btoa(bin);
}

export function decodeStereoInt16Base64(b64: string): {
  left: Float32Array;
  right: Float32Array;
} {
  const bin = atob(b64);
  const len = bin.length;
  const bytes = new Uint8Array(len);
  for (let i = 0; i < len; i++) {
    bytes[i] = bin.charCodeAt(i);
  }
  const frames = Math.floor(len / 4);
  const left = new Float32Array(frames);
  const right = new Float32Array(frames);
  const view = new DataView(bytes.buffer);
  const inv = 1 / 32767;
  for (let i = 0; i < frames; i++) {
    left[i] = view.getInt16(i * 4, true) * inv;
    right[i] = view.getInt16(i * 4 + 2, true) * inv;
  }
  return { left, right };
}
