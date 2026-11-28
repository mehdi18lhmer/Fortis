// Fori, the Fortis mascot: one shared description of the character used by both renderers —
// the 3D scene (Fori3D.tsx) and the flat SVG fallback (ForiSvg.tsx) — so they always agree.
//
// Units: Fori's body is ~2 units tall, centred near the origin, +y up, +z towards the viewer.
// The front face of the body is flat at z = FACE_Z; face features sit just in front of it.

export type ForiPose = "wave" | "peek" | "mail" | "search" | "point" | "read" | "cheer" | "wait";
export const FORI_POSES: readonly ForiPose[] = ["wave", "peek", "mail", "search", "point", "read", "cheer", "wait"];

export type Vec3 = readonly [number, number, number];
export type Vec2 = readonly [number, number];

/** Palette from the brief. */
export const FORI_COLORS = {
  bodyTop: "#5B9BFF",
  bodyBottom: "#1A5FD8",
  limb: "#3D80F0",
  pupil: "#0B1B3F",
  cheek: "#FF8FA3",
  tongue: "#FF8FA3",
  white: "#FFFFFF",
  paper: "#F8FAFF",
  ink: "#B9C6DD",
  glass: "#CFE2FF",
  frame: "#0B1B3F",
} as const;

/** Shield outline as cubic Bézier segments [cp1, cp2, end], starting at SHIELD_START (top centre). */
export const SHIELD_START: Vec2 = [0, 0.95];
export const SHIELD_SEGMENTS: readonly (readonly [Vec2, Vec2, Vec2])[] = [
  // rounded top-right shoulder
  [[0.46, 0.95], [0.85, 0.9], [0.85, 0.44]],
  // right side sweeping into the soft point
  [[0.85, -0.3], [0.42, -0.78], [0, -1.0]],
  // left side, mirrored
  [[-0.42, -0.78], [-0.85, -0.3], [-0.85, 0.44]],
  // rounded top-left shoulder
  [[-0.85, 0.9], [-0.46, 0.95], [0, 0.95]],
];

/** Extrusion: depth 0.5 + bevel thickness 0.15 each side → flat front face at z = 0.4. */
export const BODY = { depth: 0.5, bevelSize: 0.12, bevelThickness: 0.15, bevelSegments: 8 } as const;
export const FACE_Z = BODY.depth / 2 + BODY.bevelThickness; // 0.4

export const EYE = { x: 0.3, y: 0.14, rx: 0.19, ry: 0.22, pupil: 0.095, look: 0.075 } as const;
export const CHEEK = { x: 0.56, y: -0.1, r: 0.1, opacity: 0.55 } as const;
export const MOUTH_Y = -0.22;

export const SHOULDER_R: Vec3 = [0.7, -0.24, 0.12];
export const SHOULDER_L: Vec3 = [-0.7, -0.24, 0.12];
export const LIMB = { arm: 0.12, hand: 0.165 } as const;

export type Eyes = "open" | "happy";
export type Mouth = "smile" | "shy" | "open" | "neutral";
export type Prop = "envelope" | "magnifier" | "glasses" | "paper";

export interface PoseSpec {
  handR: Vec3;
  handL: Vec3;
  /** Where the pupils look, -1..1 on each axis (+x right, +y up). */
  gaze: Vec2;
  eyes: Eyes;
  mouth: Mouth;
  props: readonly Prop[];
  /** Looping motion on top of the idle bob. */
  motion?: "wave" | "jump";
  /** Hands slightly larger (covering the eyes). */
  bigHands?: boolean;
}

const REST_L: Vec3 = [-1.02, -0.64, 0.2];

export const POSES: Record<ForiPose, PoseSpec> = {
  wave: { handR: [1.2, 0.56, 0.42], handL: REST_L, gaze: [0.05, 0.05], eyes: "open", mouth: "smile", props: [], motion: "wave" },
  peek: { handR: [0.3, 0.14, 0.66], handL: [-0.3, 0.14, 0.66], gaze: [0, 0], eyes: "open", mouth: "shy", props: [], bigHands: true },
  mail: { handR: [0.4, -0.66, 0.66], handL: [-0.4, -0.66, 0.66], gaze: [0, 0], eyes: "happy", mouth: "open", props: ["envelope"] },
  search: { handR: [0.98, 0.16, 0.46], handL: REST_L, gaze: [0.65, 0.6], eyes: "open", mouth: "smile", props: ["magnifier"] },
  point: { handR: [1.28, -0.8, 0.36], handL: REST_L, gaze: [0.7, -0.6], eyes: "open", mouth: "smile", props: [] },
  read: { handR: [0.36, -0.64, 0.66], handL: [-0.36, -0.64, 0.66], gaze: [0, -0.75], eyes: "open", mouth: "neutral", props: ["glasses", "paper"] },
  cheer: { handR: [1.16, 0.84, 0.3], handL: [-1.16, 0.84, 0.3], gaze: [0, 0.1], eyes: "happy", mouth: "open", props: [], motion: "jump" },
  wait: { handR: [0.92, -0.74, 0.32], handL: [-0.92, -0.74, 0.32], gaze: [-0.65, -0.55], eyes: "open", mouth: "neutral", props: [] },
};

/** Mouth curves as quadratic Béziers [start, control, end] in face coordinates. */
export const MOUTH_CURVES: Record<Exclude<Mouth, "open">, readonly [Vec2, Vec2, Vec2]> = {
  smile: [[-0.13, MOUTH_Y + 0.02], [0, MOUTH_Y - 0.11], [0.13, MOUTH_Y + 0.02]],
  shy: [[-0.07, MOUTH_Y], [0, MOUTH_Y - 0.06], [0.07, MOUTH_Y]],
  neutral: [[-0.08, MOUTH_Y - 0.02], [0, MOUTH_Y - 0.045], [0.08, MOUTH_Y - 0.02]],
};
/** Open happy mouth: a half-disc hanging from the mouth line. */
export const OPEN_MOUTH = { y: MOUTH_Y + 0.02, r: 0.13 } as const;

/** Happy closed eye (^): quadratic arc relative to the eye centre. */
export const HAPPY_EYE: readonly [Vec2, Vec2, Vec2] = [[-0.12, -0.03], [0, 0.13], [0.12, -0.03]];

/** Props, positioned in body space. */
export const ENVELOPE = { center: [0, -0.66, 0.62] as Vec3, w: 0.82, h: 0.54 } as const;
export const PAPER = { center: [0, -0.62, 0.62] as Vec3, w: 0.74, h: 0.58, lines: 4 } as const;
export const MAGNIFIER = { ring: [0.86, 0.56, 0.5] as Vec3, r: 0.21, tube: 0.04 } as const;
export const GLASSES = { r: 0.17, tube: 0.025, z: FACE_Z + 0.14 } as const;

/** Idle and loop timings from the brief. */
export const MOTION = {
  bobAmplitude: 0.06,
  bobSeconds: 3.2,
  swayDegrees: 4,
  waveDegrees: 25,
  waveSeconds: 1.2,
  jumpSeconds: 0.9,
  jumpHeight: 0.22,
  blinkMs: 120,
  blinkMinS: 3,
  blinkMaxS: 5,
} as const;

/** SVG path for the shield outline in body coordinates (y up — the SVG flips the whole drawing). */
export function shieldPath(): string {
  const [sx, sy] = SHIELD_START;
  return (
    `M${sx} ${sy} ` +
    SHIELD_SEGMENTS.map(([c1, c2, e]) => `C${c1[0]} ${c1[1]} ${c2[0]} ${c2[1]} ${e[0]} ${e[1]}`).join(" ") +
    " Z"
  );
}
