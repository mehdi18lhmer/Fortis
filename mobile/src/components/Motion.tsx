// The design's motion: fPop (rise + fade + scale in), fBob (gentle float), fKb (Ken Burns).
// All of it switches off when the OS "Reduce Motion" setting is on.
import { useEffect, useState, type ReactNode } from "react";
import { AccessibilityInfo, Animated, Easing, type StyleProp, type ViewStyle } from "react-native";
import { motion } from "../theme";

export function useReducedMotion(): boolean {
  const [reduced, setReduced] = useState(false);
  useEffect(() => {
    let mounted = true;
    AccessibilityInfo.isReduceMotionEnabled().then((value) => mounted && setReduced(value));
    const sub = AccessibilityInfo.addEventListener("reduceMotionChanged", setReduced);
    return () => {
      mounted = false;
      sub.remove();
    };
  }, []);
  return reduced;
}

/** cubic-bezier(.2,.8,.2,1) — the design's easing. */
export const EASE_OUT = Easing.bezier(0.2, 0.8, 0.2, 1);

interface PopProps {
  children: ReactNode;
  /** Seconds, like the CSS `animation-delay`. */
  delay?: number;
  /** Re-runs the entrance when it flips to true (e.g. an onboarding page becoming visible). */
  active?: boolean;
  style?: StyleProp<ViewStyle>;
}

/** Fade + rise + scale in (fPop). */
export function Pop({ children, delay = 0, active = true, style }: PopProps) {
  const reduced = useReducedMotion();
  const progress = useState(() => new Animated.Value(reduced ? 1 : 0))[0];

  useEffect(() => {
    if (reduced) {
      progress.setValue(1);
      return;
    }
    if (!active) {
      progress.setValue(0);
      return;
    }
    const animation = Animated.timing(progress, {
      toValue: 1,
      duration: motion.popMs,
      delay: delay * 1000,
      easing: EASE_OUT,
      useNativeDriver: true,
    });
    animation.start();
    return () => animation.stop();
  }, [active, delay, progress, reduced]);

  return (
    <Animated.View
      style={[
        style,
        {
          opacity: progress,
          transform: [
            { translateY: progress.interpolate({ inputRange: [0, 1], outputRange: [18, 0] }) },
            { scale: progress.interpolate({ inputRange: [0, 1], outputRange: [0.94, 1] }) },
          ],
        },
      ]}
    >
      {children}
    </Animated.View>
  );
}

/** Endless gentle float, 8pt up and back over 5s (fBob). */
export function Bob({ children, delay = 0, style }: { children: ReactNode; delay?: number; style?: StyleProp<ViewStyle> }) {
  const reduced = useReducedMotion();
  const y = useState(() => new Animated.Value(0))[0];

  useEffect(() => {
    if (reduced) return;
    const half = motion.bobMs / 2;
    const loop = Animated.loop(
      Animated.sequence([
        Animated.timing(y, { toValue: -8, duration: half, easing: Easing.inOut(Easing.ease), useNativeDriver: true }),
        Animated.timing(y, { toValue: 0, duration: half, easing: Easing.inOut(Easing.ease), useNativeDriver: true }),
      ]),
    );
    const timer = setTimeout(() => loop.start(), delay * 1000);
    return () => {
      clearTimeout(timer);
      loop.stop();
    };
  }, [delay, reduced, y]);

  return <Animated.View style={[style, { transform: [{ translateY: y }] }]}>{children}</Animated.View>;
}

/** Slow zoom-out from 1.12 to 1 (fKb). */
export function KenBurns({ children, active = true, style }: { children: ReactNode; active?: boolean; style?: StyleProp<ViewStyle> }) {
  const reduced = useReducedMotion();
  const scale = useState(() => new Animated.Value(reduced ? 1 : 1.12))[0];

  useEffect(() => {
    if (reduced || !active) return;
    scale.setValue(1.12);
    const animation = Animated.timing(scale, { toValue: 1, duration: motion.kenBurnsMs, easing: Easing.out(Easing.ease), useNativeDriver: true });
    animation.start();
    return () => animation.stop();
  }, [active, reduced, scale]);

  return <Animated.View style={[style, { transform: [{ scale }] }]}>{children}</Animated.View>;
}
