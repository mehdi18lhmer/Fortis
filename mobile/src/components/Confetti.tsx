// One burst of confetti that falls once across the screen (the "You're all set" screen).
// Decorative: ignores touches and is hidden from screen readers. With Reduce Motion on, the pieces
// are drawn still, scattered over the top of the screen.
import { useEffect, useState } from "react";
import { Animated, Easing, StyleSheet, useWindowDimensions, View } from "react-native";
import { colors } from "../theme";
import { useReducedMotion } from "./Motion";

const COLORS = [colors.primary, colors.primaryMuted, colors.notify, colors.warning, colors.ink, colors.primaryPale];
const COUNT = 32;

interface Piece {
  x: number;
  /** Where it rests when motion is reduced, as a fraction of the screen height. */
  restY: number;
  w: number;
  h: number;
  color: string;
  spin: number;
  drift: number;
  delay: number;
  duration: number;
}

function makePieces(): Piece[] {
  return Array.from({ length: COUNT }, (_, i) => ({
    x: Math.random(),
    restY: 0.04 + Math.random() * 0.5,
    w: 4 + Math.random() * 4,
    h: 6 + Math.random() * 6,
    color: COLORS[i % COLORS.length]!,
    spin: (Math.random() < 0.5 ? -1 : 1) * (180 + Math.random() * 540),
    drift: (Math.random() - 0.5) * 80,
    delay: Math.random() * 700,
    duration: 2400 + Math.random() * 1600,
  }));
}

export function Confetti() {
  const reduced = useReducedMotion();
  const { width, height } = useWindowDimensions();
  const [pieces] = useState(makePieces);
  const [progress] = useState(() => pieces.map(() => new Animated.Value(0)));

  useEffect(() => {
    if (reduced) return;
    const fall = Animated.parallel(
      pieces.map((p, i) =>
        Animated.timing(progress[i]!, { toValue: 1, duration: p.duration, delay: p.delay, easing: Easing.in(Easing.quad), useNativeDriver: true }),
      ),
    );
    fall.start();
    return () => fall.stop();
  }, [reduced, pieces, progress]);

  return (
    <View style={StyleSheet.absoluteFill} pointerEvents="none" accessibilityElementsHidden importantForAccessibility="no-hide-descendants">
      {pieces.map((p, i) => {
        const base = { position: "absolute" as const, left: p.x * width, width: p.w, height: p.h, borderRadius: 1.5, backgroundColor: p.color };
        if (reduced) {
          return <View key={i} style={[base, { top: p.restY * height, transform: [{ rotate: `${p.spin % 90}deg` }] }]} />;
        }
        const v = progress[i]!;
        return (
          <Animated.View
            key={i}
            style={[
              base,
              {
                top: -20,
                opacity: v.interpolate({ inputRange: [0, 0.85, 1], outputRange: [1, 1, 0] }),
                transform: [
                  { translateY: v.interpolate({ inputRange: [0, 1], outputRange: [0, height + 40] }) },
                  { translateX: v.interpolate({ inputRange: [0, 1], outputRange: [0, p.drift] }) },
                  { rotate: v.interpolate({ inputRange: [0, 1], outputRange: ["0deg", `${p.spin}deg`] }) },
                ],
              },
            ]}
          />
        );
      })}
    </View>
  );
}
