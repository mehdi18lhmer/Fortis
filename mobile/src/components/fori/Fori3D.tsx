// Fori in 3D — procedural (no model files), rendered with @react-three/fiber/native on expo-gl.
// Everything animates inside one useFrame loop with springs on refs, so a pose change or a blink never
// re-renders React; only the GL scene updates (keeps it at 60fps on mid-range Android).
import { createRoot, extend, useFrame, type ReconcilerRoot } from "@react-three/fiber/native";
import { GLView, type ExpoWebGLRenderingContext } from "expo-gl";
import { Component, useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState, type MutableRefObject, type ReactNode } from "react";
import { PixelRatio, View } from "react-native";
import * as THREE from "three";
import { mergeVertices } from "three/examples/jsm/utils/BufferGeometryUtils.js";
import {
  BODY,
  CHEEK,
  ENVELOPE,
  EYE,
  FACE_Z,
  FORI_COLORS,
  GLASSES,
  HAPPY_EYE,
  LIMB,
  MAGNIFIER,
  MOTION,
  MOUTH_CURVES,
  OPEN_MOUTH,
  PAPER,
  POSES,
  SHIELD_SEGMENTS,
  SHIELD_START,
  SHOULDER_L,
  SHOULDER_R,
  type ForiPose,
  type Mouth,
  type PoseSpec,
  type Prop,
  type Vec2,
  type Vec3,
} from "./poses";

import { blinkScale, cheerMotion, foriRenderSize, greetingMotion, idleMotion, Spring } from "./motion";

/* ───────────── springs ───────────── */

const springs3 = (v: Vec3) => [new Spring(v[0]), new Spring(v[1]), new Spring(v[2])] as const;

/* ───────────── geometry helpers ───────────── */

/** Puffy shield body: extruded outline, smooth normals, vertical vertex-colour gradient. */
function makeBody(): THREE.BufferGeometry {
  const shape = new THREE.Shape();
  shape.moveTo(SHIELD_START[0], SHIELD_START[1]);
  for (const [c1, c2, e] of SHIELD_SEGMENTS) shape.bezierCurveTo(c1[0], c1[1], c2[0], c2[1], e[0], e[1]);
  const extruded = new THREE.ExtrudeGeometry(shape, {
    depth: BODY.depth,
    bevelEnabled: true,
    bevelSize: BODY.bevelSize,
    bevelThickness: BODY.bevelThickness,
    bevelSegments: BODY.bevelSegments,
    curveSegments: 28,
  });
  extruded.translate(0, 0, -BODY.depth / 2);
  // Extrude gives flat per-face normals; merge shared vertices and recompute for a soft vinyl look.
  extruded.deleteAttribute("uv");
  extruded.deleteAttribute("normal");
  const geo = mergeVertices(extruded, 1e-4);
  geo.computeVertexNormals();
  geo.computeBoundingBox();
  const { min, max } = geo.boundingBox!;
  const top = new THREE.Color(FORI_COLORS.bodyTop);
  const bottom = new THREE.Color(FORI_COLORS.bodyBottom);
  const pos = geo.getAttribute("position");
  const colors = new Float32Array(pos.count * 3);
  const c = new THREE.Color();
  for (let i = 0; i < pos.count; i++) {
    c.copy(bottom).lerp(top, (pos.getY(i) - min.y) / (max.y - min.y));
    colors[i * 3] = c.r;
    colors[i * 3 + 1] = c.g;
    colors[i * 3 + 2] = c.b;
  }
  geo.setAttribute("color", new THREE.BufferAttribute(colors, 3));
  extruded.dispose();
  return geo;
}

/** Soft radial blob (alpha falls off to the edge) for the contact shadow and the body highlight. */
function radialTexture(): THREE.DataTexture {
  const n = 64;
  const data = new Uint8Array(n * n * 4);
  for (let y = 0; y < n; y++) {
    for (let x = 0; x < n; x++) {
      const dx = (x + 0.5) / n - 0.5;
      const dy = (y + 0.5) / n - 0.5;
      const r = Math.min(1, Math.sqrt(dx * dx + dy * dy) * 2);
      const i = (y * n + x) * 4;
      // alphaMap samples the green channel, so the falloff goes in RGB.
      data[i] = data[i + 1] = data[i + 2] = Math.round(255 * (1 - r) ** 2);
      data[i + 3] = 255;
    }
  }
  const tex = new THREE.DataTexture(data, n, n, THREE.RGBAFormat);
  tex.minFilter = THREE.LinearFilter;
  tex.magFilter = THREE.LinearFilter;
  tex.needsUpdate = true;
  return tex;
}

const curve2 = ([a, b, c]: readonly [Vec2, Vec2, Vec2], z: number) =>
  new THREE.QuadraticBezierCurve3(new THREE.Vector3(a[0], a[1], z), new THREE.Vector3(b[0], b[1], z), new THREE.Vector3(c[0], c[1], z));

const UP = new THREE.Vector3(0, 1, 0);
const Z_AXIS = new THREE.Vector3(0, 0, 1);
const tmpA = new THREE.Vector3();
const tmpB = new THREE.Vector3();
const tmpDir = new THREE.Vector3();

/** Places a unit-length capsule (or cylinder) between two points. */
function orientBetween(mesh: THREE.Object3D, from: THREE.Vector3, to: THREE.Vector3, unitLength: number) {
  tmpDir.subVectors(to, from);
  const len = Math.max(0.001, tmpDir.length());
  mesh.position.copy(from).addScaledVector(tmpDir, 0.5);
  mesh.quaternion.setFromUnitVectors(UP, tmpDir.normalize());
  mesh.scale.set(1, len / unitLength, 1);
}

const MOUTHS: readonly Mouth[] = ["smile", "shy", "neutral", "open"];
const PROPS: readonly Prop[] = ["envelope", "magnifier", "glasses", "paper"];

type PartKey =
  | "root" | "squash" | "shadow" | "armR" | "armL" | "handR" | "handL"
  | "eye0" | "eye1" | "pupil0" | "pupil1" | "happy0" | "happy1"
  | `mouth_${Mouth}` | `prop_${Prop}`;

interface AnimState {
  handR: ReturnType<typeof springs3>;
  handL: ReturnType<typeof springs3>;
  gaze: [Spring, Spring];
  happy: Spring;
  bigHands: Spring;
  wave: Spring;
  jump: Spring;
  mouths: Record<Mouth, Spring>;
  props: Record<Prop, Spring>;
  nextBlink: number;
  blinkUntil: number;
  compiled: boolean;
  elapsed: number;
}

/** Springs start at the pose showing on the first frame, so Fori doesn't animate in from nowhere. */
function createAnim(p: PoseSpec, now: number): AnimState {
  return {
    handR: springs3(p.handR),
    handL: springs3(p.handL),
    gaze: [new Spring(p.gaze[0]), new Spring(p.gaze[1])],
    happy: new Spring(p.eyes === "happy" ? 1 : 0),
    bigHands: new Spring(p.bigHands ? 1 : 0),
    wave: new Spring(p.motion === "wave" ? 1 : 0),
    jump: new Spring(p.motion === "jump" ? 1 : 0),
    mouths: Object.fromEntries(MOUTHS.map((m) => [m, new Spring(p.mouth === m ? 1 : 0)])) as Record<Mouth, Spring>,
    props: Object.fromEntries(PROPS.map((k) => [k, new Spring(p.props.includes(k) ? 1 : 0)])) as Record<Prop, Spring>,
    nextBlink: now + 2 + Math.random() * 2,
    blinkUntil: 0,
    compiled: false,
    elapsed: now,
  };
}

/* ───────────── the character ───────────── */

/** `poseRef` is read every frame, so pose changes never re-render the GL tree. */
function ForiModel({ poseRef }: { poseRef: MutableRefObject<ForiPose> }) {
  // Geometry and materials are created once per mounted Fori and disposed with it.
  const assets = useMemo(() => {
    // Glossy vinyl with Phong: a tight white specular highlight on a soft diffuse body. It reads like the
    // brief's clearcoat but compiles and renders far faster than MeshPhysicalMaterial (whose clearcoat
    // shaders froze the app for minutes on the iOS simulator and are heavy on mid-range Android).
    const vinyl = { shininess: 65, specular: new THREE.Color("#91ACD8") };
    const blob = radialTexture();
    return {
      body: makeBody(),
      bodyMat: new THREE.MeshPhongMaterial({ ...vinyl, vertexColors: true }),
      limbMat: new THREE.MeshPhongMaterial({ ...vinyl, color: FORI_COLORS.limb }),
      arm: new THREE.CapsuleGeometry(LIMB.arm, 1, 6, 14),
      hand: new THREE.SphereGeometry(LIMB.hand, 24, 16),
      eyeWhite: new THREE.SphereGeometry(1, 28, 20),
      whiteMat: new THREE.MeshPhongMaterial({ ...vinyl, color: FORI_COLORS.white }),
      pupilMat: new THREE.MeshPhongMaterial({ ...vinyl, color: FORI_COLORS.pupil }),
      glintMat: new THREE.MeshBasicMaterial({ color: FORI_COLORS.white }),
      cheek: new THREE.CircleGeometry(CHEEK.r, 28),
      cheekMat: new THREE.MeshBasicMaterial({ color: FORI_COLORS.cheek, transparent: true, opacity: CHEEK.opacity, depthWrite: false }),
      happyEye: new THREE.TubeGeometry(curve2(HAPPY_EYE, 0), 20, 0.03, 8),
      mouthTubes: {
        smile: new THREE.TubeGeometry(curve2(MOUTH_CURVES.smile, 0), 24, 0.026, 8),
        shy: new THREE.TubeGeometry(curve2(MOUTH_CURVES.shy, 0), 16, 0.024, 8),
        neutral: new THREE.TubeGeometry(curve2(MOUTH_CURVES.neutral, 0), 16, 0.024, 8),
      },
      openMouth: new THREE.CircleGeometry(OPEN_MOUTH.r, 28, Math.PI, Math.PI),
      tongue: new THREE.CircleGeometry(0.07, 24),
      tongueMat: new THREE.MeshBasicMaterial({ color: FORI_COLORS.tongue }),
      blob,
      shadowMat: new THREE.MeshBasicMaterial({ color: "#0B1B3F", alphaMap: blob, transparent: true, opacity: 0.22, depthWrite: false }),
      highlightMat: new THREE.MeshBasicMaterial({ color: FORI_COLORS.white, alphaMap: blob, transparent: true, opacity: 0.35, depthWrite: false }),
      unitPlane: new THREE.PlaneGeometry(1, 1),
      paperMat: new THREE.MeshPhongMaterial({ color: FORI_COLORS.paper, shininess: 10, specular: new THREE.Color("#222222") }),
      inkMat: new THREE.MeshBasicMaterial({ color: FORI_COLORS.ink }),
      frameMat: new THREE.MeshPhongMaterial({ ...vinyl, color: FORI_COLORS.frame }),
      glassMat: new THREE.MeshPhongMaterial({ ...vinyl, color: FORI_COLORS.glass, transparent: true, opacity: 0.4, depthWrite: false }),
      ring: new THREE.TorusGeometry(MAGNIFIER.r, MAGNIFIER.tube, 12, 40),
      lensRing: new THREE.TorusGeometry(GLASSES.r, GLASSES.tube, 10, 36),
      disc: new THREE.CircleGeometry(MAGNIFIER.r, 32),
      rod: new THREE.CylinderGeometry(0.035, 0.035, 1, 10),
      flap: (() => {
        const s = new THREE.Shape();
        s.moveTo(-ENVELOPE.w / 2, ENVELOPE.h / 2);
        s.lineTo(ENVELOPE.w / 2, ENVELOPE.h / 2);
        s.lineTo(0, 0);
        s.closePath();
        return new THREE.ShapeGeometry(s);
      })(),
      flapMat: new THREE.MeshBasicMaterial({ color: "#DCE6F7" }),
    };
  }, []);

  useEffect(
    () => () => {
      for (const value of Object.values(assets)) {
        if (value && typeof value === "object" && "dispose" in value) (value as { dispose: () => void }).dispose();
      }
      Object.values(assets.mouthTubes).forEach((g) => g.dispose());
    },
    [assets],
  );

  // Scene-graph parts, collected by callback refs (read only inside the frame loop).
  const parts = useRef<Partial<Record<PartKey, THREE.Object3D>>>({});
  const bind = useCallback(
    (key: PartKey) => (obj: THREE.Object3D | null) => {
      if (obj) parts.current[key] = obj;
      else delete parts.current[key];
    },
    [],
  );

  // Springs and timers, created on the first frame from the pose showing then.
  const anim = useRef<AnimState | null>(null);

  const shoulderR = useMemo(() => new THREE.Vector3(...SHOULDER_R), []);
  const shoulderL = useMemo(() => new THREE.Vector3(...SHOULDER_L), []);

  useFrame((state, delta) => {
    if (!anim.current) anim.current = createAnim(POSES[poseRef.current], 0);
    const a = anim.current;
    const P = parts.current;
    // First frame: compile every material while all parts (props, both eye styles, every mouth) are still
    // visible — otherwise the first time a pose shows a new part, its shader compiles mid-animation.
    if (!a.compiled) {
      state.gl.compile(state.scene, state.camera);
      a.compiled = true;
    }
    const p = POSES[poseRef.current];
    // A suspended screen resumes from its last pose rather than skipping through the loop.
    const dt = Math.min(delta, 1 / 15);
    a.elapsed += dt;
    const t = a.elapsed;
    const TAU = Math.PI * 2;
    const idle = idleMotion(t);
    const greeting = greetingMotion(t, MOTION.waveSeconds);

    // Idle bob and sway.
    let y = Math.sin((t * TAU) / MOTION.bobSeconds) * MOTION.bobAmplitude;
    const sway = Math.sin((t * TAU) / (MOTION.bobSeconds * 1.6)) * THREE.MathUtils.degToRad(MOTION.swayDegrees);

    // Smooth takeoff/landing and a soft, continuous squash; pose switches retain their spring blend.
    const jumpW = Math.max(0, a.jump.step(p.motion === "jump" ? 1 : 0, dt));
    const cheer = cheerMotion(t / MOTION.jumpSeconds, MOTION.jumpHeight);
    y += cheer.lift * jumpW;
    const sy = (1 + (cheer.scaleY - 1) * jumpW) * (1 + idle.breath);

    if (P.root) {
      P.root.position.y = y;
      P.root.rotation.z = sway;
      P.root.rotation.y = idle.yaw;
      P.root.rotation.x = idle.pitch;
    }
    if (P.squash) P.squash.scale.set(1 + (1 - sy) * 0.55, sy, 1);
    if (P.shadow) {
      const s = 1 - (y + MOTION.bobAmplitude) * 0.9;
      P.shadow.scale.set(1.7 * s, 0.32 * s, 1);
      const shadow = P.shadow as THREE.Mesh<THREE.BufferGeometry, THREE.MeshBasicMaterial>;
      shadow.material.opacity = Math.max(0.1, 0.22 - Math.max(0, y) * 0.3);
    }

    // Hands (springs), with the wave rotation around the shoulder on top.
    const wavePose = p.motion === "wave";
    const right = wavePose ? POSES.wait.handR : p.handR;
    const handIdle = p.props.length === 0 && !p.bigHands ? 1 : 0;
    tmpA.set(
      a.handR[0].step(wavePose ? THREE.MathUtils.lerp(right[0], p.handR[0], greeting.lift) : right[0], dt),
      a.handR[1].step(wavePose ? THREE.MathUtils.lerp(right[1], p.handR[1], greeting.lift) : right[1], dt) + idle.handR * handIdle,
      a.handR[2].step(wavePose ? THREE.MathUtils.lerp(right[2], p.handR[2], greeting.lift) : right[2], dt),
    );
    tmpB.set(a.handL[0].step(p.handL[0], dt), a.handL[1].step(p.handL[1], dt) + idle.handL * handIdle, a.handL[2].step(p.handL[2], dt));
    const waveW = a.wave.step(p.motion === "wave" ? 1 : 0, dt);
    if (waveW > 0.001) {
      const angle = greeting.swing * THREE.MathUtils.degToRad(MOTION.waveDegrees) * waveW;
      tmpA.sub(shoulderR).applyAxisAngle(Z_AXIS, angle).add(shoulderR);
    }
    if (P.armR) orientBetween(P.armR, shoulderR, tmpA, 1 + 2 * LIMB.arm);
    if (P.armL) orientBetween(P.armL, shoulderL, tmpB, 1 + 2 * LIMB.arm);
    const handScale = 1 + 0.25 * a.bigHands.step(p.bigHands ? 1 : 0, dt);
    if (P.handR) {
      P.handR.position.copy(tmpA);
      P.handR.scale.setScalar(handScale);
    }
    if (P.handL) {
      P.handL.position.copy(tmpB);
      P.handL.scale.setScalar(handScale);
    }

    // Eyes: gaze, blink every 3–5s, open ↔ happy (^ ^) cross-scale.
    const gx = a.gaze[0].step(THREE.MathUtils.clamp(p.gaze[0] + idle.gazeX, -1, 1), dt);
    const gy = a.gaze[1].step(THREE.MathUtils.clamp(p.gaze[1] + idle.gazeY, -1, 1), dt);
    if (t > a.nextBlink) {
      a.blinkUntil = t + MOTION.blinkMs / 1000;
      a.nextBlink = t + MOTION.blinkMinS + Math.random() * (MOTION.blinkMaxS - MOTION.blinkMinS);
    }
    const blink = blinkScale(a.blinkUntil - t, MOTION.blinkMs / 1000);
    const h = THREE.MathUtils.clamp(a.happy.step(p.eyes === "happy" ? 1 : 0, dt), 0, 1);
    [P.eye0, P.eye1].forEach((o) => o?.scale.set(Math.max(0.001, 1 - h), Math.max(0.001, (1 - h) * blink), 1));
    [P.pupil0, P.pupil1].forEach((o) => o?.position.set(gx * EYE.look, gy * EYE.look, 0));
    [P.happy0, P.happy1].forEach((o) => o?.scale.setScalar(Math.max(0.001, h)));

    // Mouth and props scale in/out.
    for (const m of MOUTHS) {
      const v = Math.max(0.001, a.mouths[m].step(p.mouth === m ? 1 : 0, dt));
      const obj = P[`mouth_${m}`];
      if (obj) {
        obj.scale.setScalar(v);
        obj.visible = v > 0.01;
      }
    }
    for (const k of PROPS) {
      const v = Math.max(0.001, a.props[k].step(p.props.includes(k) ? 1 : 0, dt));
      const obj = P[`prop_${k}`];
      if (obj) {
        obj.scale.setScalar(v);
        obj.visible = v > 0.01;
      }
    }
  });

  // Magnifier handle: from the lens edge towards the hand that holds it.
  const handle = useMemo(() => {
    const ring = new THREE.Vector3(...MAGNIFIER.ring);
    const hand = new THREE.Vector3(...POSES.search.handR);
    const dir = hand.clone().sub(ring).normalize();
    const from = ring.clone().addScaledVector(dir, MAGNIFIER.r + MAGNIFIER.tube);
    const obj = new THREE.Object3D();
    orientBetween(obj, from, hand, 1);
    return { position: obj.position.clone(), quaternion: obj.quaternion.clone(), length: obj.scale.y };
  }, []);

  const faceZ = FACE_Z + 0.006;

  return (
    <>
      {/* Contact shadow (stays on the ground while Fori bobs). */}
      <mesh ref={bind("shadow")} geometry={assets.unitPlane} material={assets.shadowMat} position={[0, -1.24, -0.2]} />

      <group ref={bind("root")}>
        <group ref={bind("squash")} position={[0, -1.0, 0]}>
          <group position={[0, 1.0, 0]}>
            <mesh geometry={assets.body} material={assets.bodyMat} />
            {/* Soft white highlight, top-left. */}
            <mesh geometry={assets.unitPlane} material={assets.highlightMat} position={[-0.4, 0.56, FACE_Z + 0.004]} rotation={[0, 0, 0.6]} scale={[0.62, 0.3, 1]} />

            {/* Cheeks */}
            <mesh geometry={assets.cheek} material={assets.cheekMat} position={[CHEEK.x, CHEEK.y, faceZ]} />
            <mesh geometry={assets.cheek} material={assets.cheekMat} position={[-CHEEK.x, CHEEK.y, faceZ]} />

            {/* Eyes: open (white + pupil + glint) and happy arcs, cross-scaled. */}
            {[1, -1].map((side, i) => (
              <group key={side} position={[side * EYE.x, EYE.y, FACE_Z]}>
                <group ref={bind(i === 0 ? "eye0" : "eye1")}>
                  <mesh geometry={assets.eyeWhite} material={assets.whiteMat} scale={[EYE.rx, EYE.ry, 0.08]} position={[0, 0, 0.02]} />
                  <group ref={bind(i === 0 ? "pupil0" : "pupil1")}>
                    <mesh geometry={assets.eyeWhite} material={assets.pupilMat} scale={[EYE.pupil, EYE.pupil * 1.08, 0.04]} position={[0, 0, 0.09]} />
                    <mesh geometry={assets.eyeWhite} material={assets.glintMat} scale={[0.028, 0.028, 0.01]} position={[-0.03, 0.04, 0.13]} />
                  </group>
                </group>
                <mesh ref={bind(i === 0 ? "happy0" : "happy1")} geometry={assets.happyEye} material={assets.pupilMat} position={[0, -0.01, 0.03]} />
              </group>
            ))}

            {/* Mouths */}
            <mesh ref={bind("mouth_smile")} geometry={assets.mouthTubes.smile} material={assets.pupilMat} position={[0, 0, faceZ]} />
            <mesh ref={bind("mouth_shy")} geometry={assets.mouthTubes.shy} material={assets.pupilMat} position={[0, 0, faceZ]} />
            <mesh ref={bind("mouth_neutral")} geometry={assets.mouthTubes.neutral} material={assets.pupilMat} position={[0, 0, faceZ]} />
            <group ref={bind("mouth_open")} position={[0, OPEN_MOUTH.y, faceZ]}>
              <mesh geometry={assets.openMouth} material={assets.pupilMat} />
              <mesh geometry={assets.tongue} material={assets.tongueMat} position={[0, -0.085, 0.002]} scale={[1, 0.55, 1]} />
            </group>

            {/* Arms and hands */}
            <mesh ref={bind("armR")} geometry={assets.arm} material={assets.limbMat} />
            <mesh ref={bind("armL")} geometry={assets.arm} material={assets.limbMat} />
            <mesh ref={bind("handR")} geometry={assets.hand} material={assets.limbMat} />
            <mesh ref={bind("handL")} geometry={assets.hand} material={assets.limbMat} />

            {/* Props */}
            <group ref={bind("prop_glasses")}>
              {[1, -1].map((side) => (
                <mesh key={side} geometry={assets.lensRing} material={assets.frameMat} position={[side * EYE.x, EYE.y, GLASSES.z]} />
              ))}
              <mesh
                geometry={assets.rod}
                material={assets.frameMat}
                position={[0, EYE.y + 0.03, GLASSES.z]}
                rotation={[0, 0, Math.PI / 2]}
                scale={[0.6, 2 * (EYE.x - GLASSES.r), 0.6]}
              />
            </group>

            <group ref={bind("prop_envelope")} position={[...ENVELOPE.center]}>
              <mesh geometry={assets.unitPlane} material={assets.paperMat} scale={[ENVELOPE.w, ENVELOPE.h, 1]} />
              <mesh geometry={assets.flap} material={assets.flapMat} position={[0, 0, 0.004]} />
            </group>

            <group ref={bind("prop_paper")} position={[...PAPER.center]}>
              <mesh geometry={assets.unitPlane} material={assets.paperMat} scale={[PAPER.w, PAPER.h, 1]} />
              {Array.from({ length: PAPER.lines }, (_, i) => (
                <mesh
                  key={i}
                  geometry={assets.unitPlane}
                  material={assets.inkMat}
                  position={[i === PAPER.lines - 1 ? -0.1 : 0, PAPER.h / 2 - 0.13 - i * 0.11, 0.004]}
                  scale={[i === PAPER.lines - 1 ? PAPER.w * 0.42 : PAPER.w * 0.68, 0.032, 1]}
                />
              ))}
            </group>

            <group ref={bind("prop_magnifier")}>
              <group position={[...MAGNIFIER.ring]}>
                <mesh geometry={assets.ring} material={assets.frameMat} />
                <mesh geometry={assets.disc} material={assets.glassMat} />
              </group>
              <mesh geometry={assets.rod} material={assets.frameMat} position={handle.position} quaternion={handle.quaternion} scale={[1, handle.length, 1]} />
            </group>
          </group>
        </group>
      </group>
    </>
  );
}

/* ───────────── GL host ───────────── */
//
// Why not R3F's <Canvas> from "@react-three/fiber/native"? In Expo Go SDK 57 (new architecture) it creates
// the context and runs frames, but nothing ever reaches the screen (verified on the iOS simulator, with
// three 0.170 and 0.187). R3F's own createRoot on a plain expo-gl GLView renders correctly, so this host does
// exactly that: one GLView, one R3F root, frames presented with endFrameEXP. The scene stays declarative R3F.

// R3F 9 only registers three's classes inside <Canvas>; a manual root has to do it.
extend(THREE as unknown as Parameters<typeof extend>[0]);

const CAMERA = { position: [0, 0.15, 6.6] as [number, number, number], fov: 30, near: 0.1, far: 50 };

/** Reports any error thrown inside the GL scene so the caller can fall back to the SVG. */
class SceneBoundary extends Component<{ onError: (e: unknown) => void; children: ReactNode }, { failed: boolean }> {
  state = { failed: false };
  static getDerivedStateFromError() {
    return { failed: true };
  }
  componentDidCatch(error: unknown) {
    this.props.onError(error);
  }
  render() {
    return this.state.failed ? null : this.props.children;
  }
}

export interface Fori3DProps {
  pose: ForiPose;
  size: number;
  /** False pauses rendering (screen not focused, app in background). */
  active: boolean;
  /** Called once the first 3D frame is on screen (shader compilation can take a moment). */
  onReady?: () => void;
}

/** The lit scene. Rendered once into the GL root; it follows `poseRef` without re-rendering. */
function ForiScene({ poseRef, onError }: { poseRef: MutableRefObject<ForiPose>; onError: (e: unknown) => void }) {
  return (
    <SceneBoundary onError={onError}>
      {/* Soft sky/ground fill, a top-left key and a rear rim give the blue body depth. */}
      <ambientLight intensity={0.55} />
      <hemisphereLight args={["#F5FAFF", "#2C4E88", 0.75]} />
      <directionalLight position={[-3, 4, 5]} intensity={2.1} />
      <directionalLight position={[0.5, 2, -5]} intensity={1.15} />
      <ForiModel poseRef={poseRef} />
    </SceneBoundary>
  );
}

/**
 * R3F's configure() resets anything that isn't passed, so always pass the full settings.
 * expo-gl renders at the view's native density, so dpr must match the drawing buffer.
 */
function rootSettings(size: { width: number; height: number }, running: boolean) {
  return {
    size: { ...size, top: 0, left: 0 },
    dpr: PixelRatio.get(),
    frameloop: running ? ("always" as const) : ("never" as const),
    camera: CAMERA,
    // No filmic tone mapping: keeps the palette's blues (#5B9BFF → #1A5FD8) true.
    flat: true,
  };
}

export function Fori3D({ pose, size, active, onReady }: Fori3DProps) {
  const [error, setError] = useState<unknown>(null);
  // Re-throw scene errors during render so the parent's boundary hides the 3D layer.
  if (error) throw error;

  const root = useRef<ReconcilerRoot<HTMLCanvasElement> | null>(null);
  const lifecycle = useRef({ alive: true, generation: 0 });
  const viewSize = useRef({ width: 0, height: 0 });
  // Latest props for the GL callbacks and the frame loop, updated after each render.
  const poseRef = useRef(pose);
  const latest = useRef({ active, onReady });
  useLayoutEffect(() => {
    poseRef.current = pose;
    latest.current = { active, onReady };
  });

  // Stable for the life of the view: giving GLView a new onContextCreate or style on a re-render left
  // frames going to a surface that was no longer shown.
  const onContextCreate = useCallback(async (gl: ExpoWebGLRenderingContext) => {
    const generation = ++lifecycle.current.generation;
    const ownsContext = () => lifecycle.current.alive && generation === lifecycle.current.generation;
    const width = gl.drawingBufferWidth;
    const height = gl.drawingBufferHeight;
    // The minimal canvas three.js needs; expo-gl already provides the context.
    const canvas = {
      width,
      height,
      clientWidth: width,
      clientHeight: height,
      style: {},
      addEventListener: () => {},
      removeEventListener: () => {},
      getContext: () => gl,
    } as unknown as HTMLCanvasElement;
    let pendingRoot: ReconcilerRoot<HTMLCanvasElement> | undefined;
    try {
      const r = createRoot(canvas);
      pendingRoot = r;
      viewSize.current = { width: width / PixelRatio.get(), height: height / PixelRatio.get() };
      await r.configure({
        ...rootSettings(viewSize.current, latest.current.active),
        onCreated: (state) => {
          state.gl.setClearColor(0x000000, 0);
          state.camera.lookAt(0, -0.08, 0);
          // Present every frame to the native view, even if a frame throws.
          const render = state.gl.render.bind(state.gl);
          let first = true;
          state.gl.render = (s, c) => {
            if (!ownsContext()) return;
            // Backpressure: expo-gl queues commands for its GL thread. If frames are queued faster than the GPU
            // draws them, the backlog grows, the screen shows ever-older frames and the next blocking GL call
            // freezes JS. A synchronous call (getError) waits for the previous frame to finish first, so a
            // slow GPU lowers the frame rate instead of freezing the app. On a phone this wait is ~1–2ms.
            gl.getError();
            try {
              render(s, c);
            } finally {
              gl.endFrameEXP();
            }
            if (first) {
              first = false;
              latest.current.onReady?.();
            }
          };
        },
      });
      if (!ownsContext()) {
        r.unmount();
        return;
      }
      root.current = r;
      r.render(<ForiScene poseRef={poseRef} onError={setError} />);
    } catch (e) {
      pendingRoot?.unmount();
      if (ownsContext()) setError(e);
    }
  }, []);

  // Pause or resume the render loop.
  useEffect(() => {
    if (viewSize.current.width > 0) root.current?.configure(rootSettings(viewSize.current, active));
  }, [active]);

  useEffect(() => {
    const contextLifecycle = lifecycle.current;
    contextLifecycle.alive = true;
    return () => {
      contextLifecycle.alive = false;
      contextLifecycle.generation++;
      root.current?.unmount();
      root.current = null;
    };
  }, []);

  // Small figures use native density; large ones stay within a 640px GPU budget.
  const frame = useMemo(() => {
    const inner = foriRenderSize(size, PixelRatio.get());
    return {
      outer: { width: size, height: size, alignItems: "center" as const, justifyContent: "center" as const },
      inner: { width: inner, height: inner, transform: [{ scale: size / inner }] },
    };
  }, [size]);

  return (
    <View style={frame.outer} pointerEvents="none">
      <GLView style={frame.inner} onContextCreate={onContextCreate} msaaSamples={4} />
    </View>
  );
}
