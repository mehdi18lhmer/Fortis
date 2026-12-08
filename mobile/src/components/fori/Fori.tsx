// <Fori pose="wave" size={120} accessibilityLabel="…" /> — the Fortis mascot.
//
// Shows the static SVG (ForiSvg) immediately, then fades to the 3D version (Fori3D) once its first frame is
// on screen. Stays on the SVG when:
//   • Reduce Motion is on (no loops, no blinking), or
//   • GL fails to start or throws.
// 3D starts only after screen transitions finish (shader compilation blocks JS for a moment, which would
// make the transition stutter), and renders only while its screen is focused and the app is in front.
import { useIsFocused } from "expo-router";
import { Component, useCallback, useEffect, useState, type ReactNode } from "react";
import { AppState, StyleSheet, View, type StyleProp, type ViewStyle } from "react-native";
import Animated, { cancelAnimation, Easing, ReduceMotion, useAnimatedStyle, useSharedValue, withTiming } from "react-native-reanimated";
import { useReducedMotion } from "../Motion";
import { Fori3D } from "./Fori3D";
import { ForiSvg } from "./ForiSvg";
import type { ForiPose } from "./poses";

export type { ForiPose } from "./poses";
export { FORI_POSES } from "./poses";

/**
 * `size` is Fori's own box (body and arms). The canvas around him is FRAME× larger and overflows that box
 * invisibly, leaving room for raised arms, props and the cheer jump without pushing the layout around.
 */
const FRAME = 1.6;

/** Lets the SVG paint and the screen transition settle before GL work (shader compilation) starts. */
const START_DELAY_MS = 350;

/** Hides the 3D layer if anything inside the GL canvas throws; the SVG underneath stays visible. */
class GLBoundary extends Component<{ children: ReactNode; onFailure: () => void }, { failed: boolean }> {
  state = { failed: false };
  static getDerivedStateFromError() {
    return { failed: true };
  }
  componentDidCatch(error: unknown) {
    this.props.onFailure();
    if (__DEV__) console.warn("[Fori] 3D unavailable, keeping the SVG version:", error);
  }
  render() {
    return this.state.failed ? null : this.props.children;
  }
}

/** False only while the app is really in the background (at launch the state can still be "unknown"). */
function useAppActive(): boolean {
  const isActive = (s: string | null | undefined) => s !== "background" && s !== "inactive";
  const [active, setActive] = useState(isActive(AppState.currentState));
  useEffect(() => {
    const sub = AppState.addEventListener("change", (s) => setActive(isActive(s)));
    return () => sub.remove();
  }, []);
  return active;
}

export interface ForiProps {
  pose: ForiPose;
  /** Width and height of Fori's own box, in points (the drawing may overflow it slightly). */
  size?: number;
  /** What Fori is doing, for screen readers (required: Fori is never purely decorative). */
  accessibilityLabel: string;
  /** Force the flat SVG version (e.g. the test screen's comparison toggle). */
  flat?: boolean;
  style?: StyleProp<ViewStyle>;
}

export function Fori({ pose, size = 120, accessibilityLabel, flat, style }: ForiProps) {
  const reduced = useReducedMotion();
  const use3D = !flat && !reduced;
  const canvas = Math.round(size * FRAME);
  const inset = (canvas - size) / 2;
  return (
    <View style={[{ width: size, height: size }, style]} accessible accessibilityRole="image" accessibilityLabel={accessibilityLabel}>
      <View pointerEvents="none" style={{ position: "absolute", width: canvas, height: canvas, left: -inset, top: -inset }}>
        {/* Keyed: switching between 3D and the flat SVG starts the layers fresh. */}
        <ForiLayers key={use3D ? "3d" : "flat"} pose={pose} size={canvas} use3D={use3D} />
      </View>
    </View>
  );
}

function ForiLayers({ pose, size, use3D }: { pose: ForiPose; size: number; use3D: boolean }) {
  const focused = useIsFocused();
  const appActive = useAppActive();

  // Start GL once the screen is idle (after its transition and after the SVG has painted), then fade the
  // 3D version in over the SVG on its first frame.
  const [start, setStart] = useState(false);
  const fade = useSharedValue(0);
  useEffect(() => {
    if (!use3D || start || !focused || !appActive) return;
    let idle: number | undefined;
    const timer = setTimeout(() => {
      idle = requestIdleCallback(() => setStart(true), { timeout: 600 });
    }, START_DELAY_MS);
    return () => {
      clearTimeout(timer);
      if (idle !== undefined) cancelIdleCallback(idle);
    };
  }, [appActive, focused, start, use3D]);
  const onReady = useCallback(() => {
    fade.set(withTiming(1, { duration: 200, easing: Easing.bezier(0.23, 1, 0.32, 1), reduceMotion: ReduceMotion.System }));
  }, [fade]);
  const onFailure = useCallback(() => {
    cancelAnimation(fade);
    fade.set(0);
  }, [fade]);
  useEffect(() => () => cancelAnimation(fade), [fade]);
  const svgStyle = useAnimatedStyle(() => ({ opacity: use3D ? 1 - fade.get() : 1 }), [use3D]);
  const sceneStyle = useAnimatedStyle(() => ({ opacity: fade.get() }));

  return (
    <>
      {/* Both layers always exist (collapsable={false}) so mounting the GL view never makes React Native
          rebuild the SVG's native view. */}
      <Animated.View
        collapsable={false}
        pointerEvents="none"
        style={[StyleSheet.absoluteFill, svgStyle]}
      >
        <ForiSvg pose={pose} size={size} />
      </Animated.View>
      <Animated.View collapsable={false} pointerEvents="none" style={[StyleSheet.absoluteFill, sceneStyle]}>
        {use3D && start ? (
          <GLBoundary onFailure={onFailure}>
            <Fori3D pose={pose} size={size} active={focused && appActive} onReady={onReady} />
          </GLBoundary>
        ) : null}
      </Animated.View>
    </>
  );
}
