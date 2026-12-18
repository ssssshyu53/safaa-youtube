import { describe, expect, it } from "vitest";
import { computeSha256Prefix, parseSkipSegmentsJson } from "../src/shared/sponsorblock";

describe("Privacy-preserving SponsorBlock client", () => {
  it("computes deterministic 4-char lowercase SHA-256 prefix", async () => {
    const prefix = await computeSha256Prefix("dQw4w9WgXcQ", 4);
    expect(prefix).toHaveLength(4);
    expect(prefix).toMatch(/^[0-9a-f]{4}$/);
  });

  it("filters skip segments strictly to targetVideoId and enabled categories", () => {
    const raw = JSON.stringify([
      {
        videoID: "vid123",
        segments: [
          { UUID: "u1", category: "sponsor", actionType: "skip", segment: [45.0, 62.5] },
          { UUID: "u2", category: "selfpromo", actionType: "skip", segment: [10.0, 18.0] },
          { UUID: "u3", category: "sponsor", actionType: "mute", segment: [20.0, 25.0] },
        ],
      },
      {
        videoID: "otherVid",
        segments: [{ UUID: "u4", category: "sponsor", actionType: "skip", segment: [1, 5] }],
      },
    ]);

    const parsed = parseSkipSegmentsJson(raw, "vid123", new Set(["sponsor"]));
    expect(parsed).toHaveLength(1);
    expect(parsed[0].uuid).toBe("u1");
    expect(parsed[0].startSec).toBe(45.0);
    expect(parsed[0].endSec).toBe(62.5);
  });
});
