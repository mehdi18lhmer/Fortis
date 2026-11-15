// Launch intro. It picks up exactly where the native launch screen leaves off (the plain "F" centred on white,
// no card), then the F shrinks and slides left while "Fortıs" appears beside it, and the whole logo fades
// into the app. With Reduce Motion on, the logo simply appears and fades.
import * as SplashScreen from "expo-splash-screen";
import { useEffect, useRef, useState } from "react";
import { AccessibilityInfo, Animated, StyleSheet, View } from "react-native";
import { colors } from "../theme";
import { FortisMark, Wordmark } from "./Logo";
import { EASE_OUT } from "./Motion";

/** Final logo: wordmark font size, mark height, gap — the same proportions as <Logo>. */
const WORD = 32;
const MARK = WORD * 1.08;
const MARK_W = (MARK * 100) / 120;
const GAP = WORD * 0.36;
/**
 * The native launch screen draws the mark 93.75pt tall (splash-icon.png is a 1024 canvas with a 1000-tall mark,
 * shown at imageWidth 96 in app.json). The intro starts at exactly that size so the hand-off is invisible.
 * The big mark is drawn at full size and scaled *down*, so it stays sharp.
 */
const BIG = 93.75;
const BIG_W = (BIG * 100) / 120;

export function LaunchIntro({ onDone }: { onDone: () => void }) {
  const progress = useRef(new Animated.Value(0)).current; // 0 = big F alone, 1 = full logo
  const exit = useRef(new Animated.Value(0)).current; // 0 = shown, 1 = faded into the app
  const [rowWidth, setRowWidth] = useState(0);

  useEffect(() => {
    if (!rowWidth) return;
    let cancelled = false;
    let run: Animated.CompositeAnimation | undefined;
    // The intro is laid out and matches the launch screen, so swap them now.
    SplashScreen.hideAsync().catch(() => {});
    AccessibilityInfo.isReduceMotionEnabled()
      .catch(() => false)
      .then((reduced) => {
        if (cancelled) return;
        run = reduced
          ? Animated.sequence([
              Animated.timing(progress, { toValue: 1, duration: 0, useNativeDriver: true }),
              Animated.delay(500),
              Animated.timing(exit, { toValue: 1, duration: 200, useNativeDriver: true }),
            ])
          : Animated.sequence([
              Animated.delay(180),
              Animated.timing(progress, { toValue: 1, duration: 720, easing: EASE_OUT, useNativeDriver: true }),
              Animated.delay(520),
              Animated.timing(exit, { toValue: 1, duration: 380, easing: EASE_OUT, useNativeDriver: true }),
            ]);
        run.start(({ finished }) => finished && onDone());
      });
    return () => {
      cancelled = true;
      run?.stop();
    };
  }, [rowWidth, progress, exit, onDone]);

  // Where the mark sits in the final logo vs. the screen centre, where the launch screen drew it.
  const shift = rowWidth / 2 - MARK_W / 2;

  return (
    <Animated.View
      style={[StyleSheet.absoluteFill, styles.screen, { opacity: exit.interpolate({ inputRange: [0, 1], outputRange: [1, 0] }) }]}
      accessible
      accessibilityLabel="Fortis"
    >
      <Animated.View
        onLayout={(e) => setRowWidth(e.nativeEvent.layout.width)}
        style={[styles.row, { opacity: rowWidth ? 1 : 0, transform: [{ scale: exit.interpolate({ inputRange: [0, 1], outputRange: [1, 1.06] }) }] }]}
      >
        <View style={styles.markBox}>
          <Animated.View
            style={[
              styles.bigMark,
              {
                transform: [
                  { translateX: progress.interpolate({ inputRange: [0, 1], outputRange: [shift, 0] }) },
                  { scale: progress.interpolate({ inputRange: [0, 1], outputRange: [1, MARK / BIG] }) },
                ],
              },
            ]}
          >
            <FortisMark size={BIG} />
          </Animated.View>
        </View>
        <Animated.View
          style={{
            opacity: progress.interpolate({ inputRange: [0.35, 1], outputRange: [0, 1], extrapolate: "clamp" }),
            transform: [{ translateX: progress.interpolate({ inputRange: [0, 1], outputRange: [-18, 0] }) }],
          }}
        >
          <Wordmark size={WORD} />
        </Animated.View>
      </Animated.View>
    </Animated.View>
  );
}

const styles = StyleSheet.create({
  screen: { backgroundColor: colors.white, alignItems: "center", justifyContent: "center", zIndex: 100 },
  row: { flexDirection: "row", alignItems: "center", gap: GAP, direction: "ltr" },
  // Takes the small mark's space in the row; the big mark is centred on it and scaled down into it.
  markBox: { width: MARK_W, height: MARK, alignItems: "center", justifyContent: "center", overflow: "visible" },
  bigMark: { position: "absolute", width: BIG_W, height: BIG, left: (MARK_W - BIG_W) / 2, top: (MARK - BIG) / 2 },
});
