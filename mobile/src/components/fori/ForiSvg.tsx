// Fori in 2D — react-native-svg, static. Same shapes, positions and poses as the 3D version (poses.ts),
// projected flat with a vertical gradient. Used when GL is unavailable or Reduce Motion is on.
import { useId } from "react";
import Svg, { Circle, Defs, Ellipse, G, Line, LinearGradient, Path, RadialGradient, Rect, Stop } from "react-native-svg";
import {
  CHEEK,
  ENVELOPE,
  EYE,
  FACE_Z,
  FORI_COLORS,
  GLASSES,
  HAPPY_EYE,
  LIMB,
  MAGNIFIER,
  MOUTH_CURVES,
  OPEN_MOUTH,
  PAPER,
  POSES,
  shieldPath,
  SHOULDER_L,
  SHOULDER_R,
  type ForiPose,
  type Vec2,
  type Vec3,
} from "./poses";

const quad = ([a, b, c]: readonly [Vec2, Vec2, Vec2], dx = 0, dy = 0) =>
  `M${a[0] + dx} ${a[1] + dy} Q${b[0] + dx} ${b[1] + dy} ${c[0] + dx} ${c[1] + dy}`;

/** Same framing as the 3D camera: ~3.5 units square, centred slightly below the origin. */
const VIEW = { x: -1.77, top: 1.69, size: 3.54 } as const;

export function ForiSvg({ pose, size }: { pose: ForiPose; size: number }) {
  const id = useId().replace(/[^a-zA-Z0-9]/g, "");
  const p = POSES[pose];
  const happy = p.eyes === "happy";
  const handR = LIMB.hand * (p.bigHands ? 1.25 : 1);

  const arm = (shoulder: Vec3, hand: Vec3, key: string) => (
    <G key={key}>
      <Line x1={shoulder[0]} y1={shoulder[1]} x2={hand[0]} y2={hand[1]} stroke={FORI_COLORS.limb} strokeWidth={LIMB.arm * 2} strokeLinecap="round" />
      <Circle cx={hand[0]} cy={hand[1]} r={handR} fill={`url(#limb${id})`} />
    </G>
  );
  // Arms whose hand is behind the face plane are drawn before the body, the rest after.
  const arms = [
    { s: SHOULDER_R, h: p.handR, k: "r" },
    { s: SHOULDER_L, h: p.handL, k: "l" },
  ];
  const behind = arms.filter((a) => a.h[2] < FACE_Z);
  const front = arms.filter((a) => a.h[2] >= FACE_Z);
  const has = (prop: (typeof p.props)[number]) => p.props.includes(prop);

  return (
    <Svg width={size} height={size} viewBox={`${VIEW.x} ${-VIEW.top} ${VIEW.size} ${VIEW.size}`}>
      <Defs>
        <LinearGradient id={`body${id}`} x1="0" y1="0" x2="0" y2="1">
          <Stop offset="0" stopColor={FORI_COLORS.bodyBottom} />
          <Stop offset="1" stopColor={FORI_COLORS.bodyTop} />
        </LinearGradient>
        <LinearGradient id={`limb${id}`} x1="0" y1="0" x2="0" y2="1">
          <Stop offset="0" stopColor={FORI_COLORS.bodyBottom} />
          <Stop offset="1" stopColor={FORI_COLORS.limb} />
        </LinearGradient>
        <RadialGradient id={`shadow${id}`} cx="0.5" cy="0.5" r="0.5">
          <Stop offset="0" stopColor={FORI_COLORS.pupil} stopOpacity={0.22} />
          <Stop offset="1" stopColor={FORI_COLORS.pupil} stopOpacity={0} />
        </RadialGradient>
        <RadialGradient id={`shine${id}`} cx="0.5" cy="0.5" r="0.5">
          <Stop offset="0" stopColor={FORI_COLORS.white} stopOpacity={0.6} />
          <Stop offset="1" stopColor={FORI_COLORS.white} stopOpacity={0} />
        </RadialGradient>
      </Defs>

      {/* y-up like the 3D scene */}
      <G transform="scale(1,-1)">
        <Ellipse cx={0} cy={-1.24} rx={0.85} ry={0.16} fill={`url(#shadow${id})`} />

        {behind.map((a) => arm(a.s, a.h, a.k))}

        <Path d={shieldPath()} fill={`url(#body${id})`} />
        <Path d={shieldPath()} fill="none" stroke={FORI_COLORS.pupil} strokeOpacity={0.08} strokeWidth={0.03} />
        <Ellipse cx={-0.4} cy={0.56} rx={0.33} ry={0.16} fill={`url(#shine${id})`} transform="rotate(34 -0.4 0.56)" />

        <Circle cx={CHEEK.x} cy={CHEEK.y} r={CHEEK.r} fill={FORI_COLORS.cheek} opacity={CHEEK.opacity} />
        <Circle cx={-CHEEK.x} cy={CHEEK.y} r={CHEEK.r} fill={FORI_COLORS.cheek} opacity={CHEEK.opacity} />

        {[1, -1].map((side) => {
          const cx = side * EYE.x;
          return happy ? (
            <Path key={side} d={quad(HAPPY_EYE, cx, EYE.y - 0.01)} stroke={FORI_COLORS.pupil} strokeWidth={0.06} strokeLinecap="round" fill="none" />
          ) : (
            <G key={side}>
              <Ellipse cx={cx} cy={EYE.y} rx={EYE.rx} ry={EYE.ry} fill={FORI_COLORS.white} />
              <Circle cx={cx + p.gaze[0] * EYE.look} cy={EYE.y + p.gaze[1] * EYE.look} r={EYE.pupil} fill={FORI_COLORS.pupil} />
              <Circle cx={cx + p.gaze[0] * EYE.look - 0.03} cy={EYE.y + p.gaze[1] * EYE.look + 0.04} r={0.028} fill={FORI_COLORS.white} />
            </G>
          );
        })}

        {p.mouth === "open" ? (
          <G>
            <Path
              d={`M${-OPEN_MOUTH.r} ${OPEN_MOUTH.y} A${OPEN_MOUTH.r} ${OPEN_MOUTH.r} 0 0 1 ${OPEN_MOUTH.r} ${OPEN_MOUTH.y} Z`}
              fill={FORI_COLORS.pupil}
            />
            <Ellipse cx={0} cy={OPEN_MOUTH.y - 0.085} rx={0.07} ry={0.0385} fill={FORI_COLORS.tongue} />
          </G>
        ) : (
          <Path d={quad(MOUTH_CURVES[p.mouth])} stroke={FORI_COLORS.pupil} strokeWidth={0.052} strokeLinecap="round" fill="none" />
        )}

        {has("glasses") ? (
          <G>
            {[1, -1].map((side) => (
              <Circle key={side} cx={side * EYE.x} cy={EYE.y} r={GLASSES.r} fill={FORI_COLORS.glass} fillOpacity={0.25} stroke={FORI_COLORS.frame} strokeWidth={GLASSES.tube * 2} />
            ))}
            <Line x1={-(EYE.x - GLASSES.r)} y1={EYE.y + 0.03} x2={EYE.x - GLASSES.r} y2={EYE.y + 0.03} stroke={FORI_COLORS.frame} strokeWidth={0.04} />
          </G>
        ) : null}

        {has("envelope") ? (
          <G>
            <Rect x={ENVELOPE.center[0] - ENVELOPE.w / 2} y={ENVELOPE.center[1] - ENVELOPE.h / 2} width={ENVELOPE.w} height={ENVELOPE.h} rx={0.04} fill={FORI_COLORS.paper} />
            <Path
              d={`M${-ENVELOPE.w / 2} ${ENVELOPE.center[1] + ENVELOPE.h / 2} L${ENVELOPE.w / 2} ${ENVELOPE.center[1] + ENVELOPE.h / 2} L0 ${ENVELOPE.center[1]} Z`}
              fill="#DCE6F7"
            />
          </G>
        ) : null}

        {has("paper") ? (
          <G>
            <Rect x={PAPER.center[0] - PAPER.w / 2} y={PAPER.center[1] - PAPER.h / 2} width={PAPER.w} height={PAPER.h} rx={0.03} fill={FORI_COLORS.paper} />
            {Array.from({ length: PAPER.lines }, (_, i) => {
              const last = i === PAPER.lines - 1;
              const w = last ? PAPER.w * 0.42 : PAPER.w * 0.68;
              const cx = last ? -0.1 : 0;
              const y = PAPER.center[1] + PAPER.h / 2 - 0.13 - i * 0.11;
              return <Rect key={i} x={cx - w / 2} y={y - 0.016} width={w} height={0.032} rx={0.016} fill={FORI_COLORS.ink} />;
            })}
          </G>
        ) : null}

        {has("magnifier") ? (
          <G>
            <Line x1={MAGNIFIER.ring[0]} y1={MAGNIFIER.ring[1]} x2={p.handR[0]} y2={p.handR[1]} stroke={FORI_COLORS.frame} strokeWidth={0.07} strokeLinecap="round" />
            <Circle cx={MAGNIFIER.ring[0]} cy={MAGNIFIER.ring[1]} r={MAGNIFIER.r} fill={FORI_COLORS.glass} fillOpacity={0.45} stroke={FORI_COLORS.frame} strokeWidth={MAGNIFIER.tube * 2} />
          </G>
        ) : null}

        {/* Hands in front of the face plane (and of any prop they hold). */}
        {front.map((a) => arm(a.s, a.h, a.k))}
      </G>
    </Svg>
  );
}
