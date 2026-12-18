import { type Claim, claimFrameUrl, claimImageUrl } from "./api";

/** One image of a claim as the reviewer sees it: the keyframe or an extra frame from the same sweep. */
export interface FrameView {
  key: string;
  src: string;
  /** For example "frame 2 of 4 at 1.2 s". */
  label: string;
  alt: string;
}

const seconds = (ms: number) => `${(ms / 1000).toFixed(1)} s`;

/** The keyframe first (0.0 s), then the extra frames in sweep order. Labels count every frame, keyframe included. */
export function claimFrames(claim: Claim): [FrameView, ...FrameView[]] {
  const extras = claim.evidenceFrames ?? [];
  const total = extras.length + 1;
  const describe = (position: number, offsetMs: number) => `frame ${position} of ${total} at ${seconds(offsetMs)}`;
  return [
    {
      key: "keyframe",
      src: claimImageUrl(claim.id),
      label: describe(1, 0),
      alt: `Keyframe captured for claim ${claim.claimId}, ${describe(1, 0)}`,
    },
    ...extras.map((frame, i) => ({
      key: `frame-${frame.index}`,
      src: claimFrameUrl(claim.id, frame.index),
      label: describe(i + 2, frame.offsetMs),
      alt: `Evidence frame for claim ${claim.claimId}, ${describe(i + 2, frame.offsetMs)}`,
    })),
  ];
}
