// Fori's full-screen moments. Three looks, all in Fortis blue and white:
//   • Hero (deep blue with slow, blurred lights of sky and white): the first visit to the chat and the sign-in / sign-up start.
//   • Soft (pale blue, Fori in a glow, one calm question): rating, privacy and waiting.
//   • Call card (a light card with a blue wave and round controls): a voice call with Fori (Vapi).
// Motion is small and stops when Reduce Motion is on.
import { useEffect, useState, type ReactNode } from "react";
import { Animated, Easing, Platform, ScrollView, StyleSheet, Text, View, useWindowDimensions, type StyleProp, type ViewStyle } from "react-native";
import { LinearGradient } from "expo-linear-gradient";
import { StatusBar } from "expo-status-bar";
import Svg, { Defs, Path, RadialGradient, Rect, Stop } from "react-native-svg";
import { useSafeAreaInsets } from "react-native-safe-area-context";
import { Fori, type ForiPose } from "./Fori";
import { callClock, emphasisParts } from "./format";
import { Icon, type IconName } from "../Icon";
import { useReducedMotion } from "../Motion";
import { Tap } from "../Tap";
import { T } from "../Text";
import { colors } from "../../theme";
import { t } from "../../i18n";

/* ───────────── Palettes ───────────── */

const hero = {
  deep: "#0A1FC4",
  base: ["#1424D6", "#1236E8", "#0A22CC"] as const,
};

const soft = {
  top: "#DCE8FF",
  middle: "#EEF3FF",
  bottom: "#F8FAFF",
  glow: "#6FA6FF",
  track: "#D3DDF0",
  button: "#C9D8F6",
  buttonPressed: "#B7CBF2",
};

/* ───────────── Hero (a living blue-and-white glow) ───────────── */

/** One soft, blurred light: a radial gradient that fades to nothing at its edge, drifting slowly. */
function Glow({ x, y, r, color, opacity, drift, ms }: { x: number; y: number; r: number; color: string; opacity: number; drift: number; ms: number }) {
  const reduced = useReducedMotion();
  const move = useLoop(reduced ? null : ms);
  const id = `g${color.slice(1)}${Math.round(r)}`;
  return <Animated.View pointerEvents="none" style={{
    position: "absolute", left: x - r, top: y - r, width: r * 2, height: r * 2,
    transform: [
      { translateX: move.interpolate({ inputRange: [0, 1], outputRange: [-drift, drift] }) },
      { translateY: move.interpolate({ inputRange: [0, 1], outputRange: [drift * 0.6, -drift * 0.6] }) },
      { scale: move.interpolate({ inputRange: [0, 1], outputRange: [1, 1.08] }) },
    ],
  }}>
    <Svg width={r * 2} height={r * 2}>
      <Defs>
        <RadialGradient id={id} cx="50%" cy="50%" r="50%">
          <Stop offset="0" stopColor={color} stopOpacity={opacity} />
          <Stop offset="0.45" stopColor={color} stopOpacity={opacity * 0.6} />
          <Stop offset="1" stopColor={color} stopOpacity={0} />
        </RadialGradient>
      </Defs>
      <Rect x={0} y={0} width={r * 2} height={r * 2} fill={`url(#${id})`} />
    </Svg>
  </Animated.View>;
}

/** Deep Fortis blue with slow, blurred lights of periwinkle, sky and white — a mesh gradient. The bottom stays deep for white text. */
export function HeroBackground() {
  const { width: w, height: h } = useWindowDimensions();
  return <View style={[StyleSheet.absoluteFill, { overflow: "hidden" }]} pointerEvents="none">
    <LinearGradient colors={hero.base} locations={[0, 0.5, 1]} style={StyleSheet.absoluteFill} />
    <Glow x={w * 0.05} y={h * 0.02} r={w * 0.85} color="#2A10B8" opacity={0.85} drift={14} ms={14000} />
    <Glow x={w * 0.95} y={h * 0.2} r={w * 0.7} color="#7C93FF" opacity={0.8} drift={22} ms={11000} />
    <Glow x={w * 0.1} y={h * 0.46} r={w * 0.62} color="#4FA6FF" opacity={0.75} drift={26} ms={13000} />
    <Glow x={w * 0.98} y={h * 0.44} r={w * 0.6} color="#F2F6FF" opacity={0.9} drift={18} ms={9000} />
    <Glow x={w * 0.6} y={h * 0.36} r={w * 0.4} color="#B9CCFF" opacity={0.55} drift={30} ms={10000} />
    <Glow x={w * 0.5} y={h * 1.02} r={w * 1.05} color="#0716B8" opacity={1} drift={10} ms={16000} />
    <LinearGradient colors={["rgba(10,31,196,0)", "rgba(8,26,180,0.78)"]} locations={[0.52, 0.92]} style={StyleSheet.absoluteFill} />
  </View>;
}

/** Fori on a white sticker, tilted a little, gently floating. */
function ForiSticker({ pose, size }: { pose: ForiPose; size: number }) {
  const reduced = useReducedMotion();
  const bob = useLoop(reduced ? null : 3200);
  const lift = bob.interpolate({ inputRange: [0, 1], outputRange: [0, -9] });
  const turn = bob.interpolate({ inputRange: [0, 1], outputRange: ["-7deg", "-3deg"] });
  const ring = size + 36;
  return <Animated.View style={[styles.sticker, { width: ring, height: ring, borderRadius: ring * 0.34, transform: [{ translateY: lift }, { rotate: turn }] }]}>
    <LinearGradient colors={["#F4F8FF", "#C9DAFF"]} start={{ x: 0.2, y: 0 }} end={{ x: 0.8, y: 1 }} style={[StyleSheet.absoluteFill, { borderRadius: ring * 0.34 - 6 }]} />
    <Fori pose={pose} size={size} accessibilityLabel={t(`fori.a11y.${pose}`)} />
  </Animated.View>;
}

/** A big title where words wrapped in *stars* are set in italic — "Get what you want *twice* as fast." */
function HeroTitle({ text, size }: { text: string; size: number }) {
  return <T size={size} weight="bold" lh={1.06} tracking={-0.035} color={colors.white} align="center" accessibilityRole="header">
    {emphasisParts(text).map((part, i) => part.italic ? <Text key={i} style={styles.italic}>{part.text}</Text> : part.text)}
  </T>;
}

/** A full-screen blue hero: Fori on a sticker at the top, a big white title at the bottom, then the actions. */
export function ForiHero({ eyebrow, title, body, pose = "wave", onClose, children }: {
  eyebrow?: string; title: string; body?: string; pose?: ForiPose; onClose?: () => void; children: ReactNode;
}) {
  const insets = useSafeAreaInsets();
  const { height } = useWindowDimensions();
  const small = height < 700;
  return <View style={[styles.flex, { backgroundColor: hero.deep }]}>
    <StatusBar style="light" />
    <HeroBackground />
    <View style={[styles.flex, { paddingTop: insets.top + 8, paddingBottom: insets.bottom + 16, paddingHorizontal: 24 }]}>
      <View style={styles.heroTop}>
        <T size={18} weight="bold" color={colors.white} tracking={-0.02}>fortis</T>
        {onClose ? <Tap onPress={onClose} accessibilityRole="button" accessibilityLabel={t("common.close")} style={styles.heroClose}>
          <Icon name="close" size={18} color={colors.white} />
        </Tap> : <View />}
      </View>
      <ScrollView style={styles.flex} contentContainerStyle={styles.heroBody} showsVerticalScrollIndicator={false}>
        <View style={{ alignItems: "center", marginTop: small ? 4 : 20 }}><ForiSticker pose={pose} size={small ? 92 : 112} /></View>
        <View style={styles.heroText}>
          {eyebrow ? <T size={12} weight="semibold" tracking={0.16} color="rgba(255,255,255,0.78)" align="center" style={{ marginBottom: 14 }}>{eyebrow}</T> : null}
          <HeroTitle text={title} size={small ? 38 : 46} />
          {body ? <T size={16} lh={1.5} color="rgba(255,255,255,0.84)" align="center" style={{ marginTop: 16, paddingHorizontal: 6 }}>{body}</T> : null}
        </View>
      </ScrollView>
      <View style={{ gap: 12, marginTop: 22 }}>{children}</View>
    </View>
  </View>;
}

/** White pill on the blue hero ("solid"), or a see-through one ("glass"). */
export function HeroButton({ label, onPress, variant = "solid", disabled, icon }: {
  label: string; onPress: () => void; variant?: "solid" | "glass"; disabled?: boolean; icon?: ReactNode;
}) {
  const solid = variant === "solid";
  return <Tap onPress={onPress} disabled={disabled} haptics={solid ? "medium" : "light"} accessibilityRole="button" accessibilityLabel={label}
    accessibilityState={{ disabled: !!disabled }} style={[styles.heroButton, solid ? styles.heroSolid : styles.heroGlass, disabled && { opacity: 0.55 }]}>
    {icon}
    <T size={16} weight="semibold" color={solid ? hero.deep : colors.white} numberOfLines={1}>{label}</T>
  </Tap>;
}

/** Plain white text link on the hero. */
export function HeroLink({ label, onPress, size = 14 }: { label: string; onPress: () => void; size?: number }) {
  return <Tap onPress={onPress} accessibilityRole="link" haptics="selection" style={{ paddingVertical: 6 }}>
    <T size={size} weight="medium" align="center" color="rgba(255,255,255,0.9)">{label}</T>
  </Tap>;
}

/** The first visit to the chat. */
export function ForiWelcome({ onContinue, onClose }: { onContinue: () => void; onClose: () => void }) {
  return <ForiHero eyebrow={t("experience.welcomeEyebrow")} title={t("experience.welcomeTitle")} body={t("experience.welcomeBody")} onClose={onClose}>
    <HeroButton label={t("experience.letsChat")} onPress={onContinue} />
    <T size={12} align="center" color="rgba(255,255,255,0.75)">{t("experience.youDecide")}</T>
  </ForiHero>;
}

/* ───────────── Soft (pale blue, Fori in a glow) ───────────── */

/** Top padding for a soft screen shown as a sheet: on iOS the sheet already sits below the status bar; Android shows it full screen. */
export function sheetTop(safeTop: number) {
  return Platform.OS === "ios" ? 16 : safeTop + 12;
}

export function SoftBackground() {
  return <>
    <StatusBar style="dark" />
    <LinearGradient colors={[soft.top, soft.middle, soft.bottom]} locations={[0, 0.45, 1]} style={StyleSheet.absoluteFill} pointerEvents="none" />
  </>;
}

/** Fori on a blurred blue glow. `pulse` breathes the glow (waiting, speaking); `float` lets Fori drift up and down. */
export function ForiGlow({ pose, size, pulse = false, float = false, label }: { pose: ForiPose; size: number; pulse?: boolean; float?: boolean; label?: string }) {
  const reduced = useReducedMotion();
  const breath = useLoop(pulse && !reduced ? 1800 : null);
  const bob = useLoop(float && !reduced ? 3400 : null);
  const lift = bob.interpolate({ inputRange: [0, 1], outputRange: [0, -Math.round(size * 0.05)] });
  const glow = Math.round(size * 2.1);
  const scale = breath.interpolate({ inputRange: [0, 1], outputRange: [0.9, 1.1] });
  return <View style={{ width: glow, height: glow, alignItems: "center", justifyContent: "center" }}>
    <Animated.View style={[StyleSheet.absoluteFill, { transform: [{ scale }] }]} pointerEvents="none">
      <Svg width={glow} height={glow}>
        <Defs>
          <RadialGradient id="foriGlow" cx="50%" cy="50%" r="50%">
            <Stop offset="0" stopColor={soft.glow} stopOpacity={0.55} />
            <Stop offset="0.55" stopColor={soft.glow} stopOpacity={0.18} />
            <Stop offset="1" stopColor={soft.glow} stopOpacity={0} />
          </RadialGradient>
        </Defs>
        <Rect x={0} y={0} width={glow} height={glow} fill="url(#foriGlow)" />
      </Svg>
    </Animated.View>
    <Animated.View style={{ transform: [{ translateY: lift }] }}>
      <Fori pose={pose} size={size} accessibilityLabel={label ?? t(`fori.a11y.${pose}`)} />
    </Animated.View>
  </View>;
}

/** The round "close" chevron in the top corner of soft screens. */
export function SoftCloseButton({ onPress, label = t("common.close") }: { onPress: () => void; label?: string }) {
  return <Tap onPress={onPress} accessibilityRole="button" accessibilityLabel={label} style={styles.softClose}>
    <Icon name="chevronDown" size={22} color={colors.ink} strokeWidth={2.2} />
  </Tap>;
}

/** The wide, calm pill at the bottom of soft screens. */
export function SoftButton({ label, onPress, disabled, style }: { label: string; onPress: () => void; disabled?: boolean; style?: StyleProp<ViewStyle> }) {
  return <Tap onPress={onPress} disabled={disabled} haptics="medium" accessibilityRole="button" accessibilityLabel={label} accessibilityState={{ disabled: !!disabled }}
    style={[styles.softButton, disabled && { opacity: 0.6 }, style]}>
    <T size={17} weight="semibold" color={colors.ink}>{label}</T>
  </Tap>;
}

/** Full-screen waiting: Fori breathing in his glow. */
export function ForiWaiting({ label = t("experience.waitTitle") }: { label?: string }) {
  const insets = useSafeAreaInsets();
  return <View style={[styles.flex, styles.center, { paddingTop: insets.top, paddingBottom: insets.bottom, paddingHorizontal: 28 }]} accessibilityLiveRegion="polite">
    <SoftBackground />
    <T size={12} weight="semibold" tracking={0.14} color={colors.muted}>FORI</T>
    <View style={{ marginVertical: 8 }}><ForiGlow pose="wait" size={130} pulse label={t("fori.a11y.wait")} /></View>
    <T size={26} weight="semibold" align="center" tracking={-0.02} accessibilityRole="header">{label}</T>
    <T size={15} lh={1.5} color={colors.ink3} align="center" style={{ marginTop: 10 }}>{t("experience.waitBody")}</T>
    <View style={{ marginTop: 26 }}><TypingDots bare /></View>
  </View>;
}

/** Three dots that rise in turn: Fori is writing. `bare` drops the grey bubble. */
export function TypingDots({ label, bare = false }: { label?: string; bare?: boolean }) {
  const reduced = useReducedMotion();
  const phase = useLoop(reduced ? null : 1100, false);
  const dots = [0, 1, 2].map(i => ({
    opacity: phase.interpolate({ inputRange: [0, i * 0.2, i * 0.2 + 0.25, i * 0.2 + 0.5, 1], outputRange: [0.35, 0.35, 1, 0.35, 0.35], extrapolate: "clamp" }),
    translateY: phase.interpolate({ inputRange: [0, i * 0.2, i * 0.2 + 0.25, i * 0.2 + 0.5, 1], outputRange: [0, 0, -3, 0, 0], extrapolate: "clamp" }),
  }));
  return <View style={bare ? styles.dotsRow : styles.typing} accessible={!!label} accessibilityLabel={label} accessibilityLiveRegion="polite">
    {dots.map((d, i) => <Animated.View key={i} style={[styles.typingDot, bare && { backgroundColor: colors.primaryMuted }, { opacity: d.opacity, transform: [{ translateY: d.translateY }] }]} />)}
  </View>;
}

/* ───────────── Call card (Vapi) ───────────── */

export function RoundButton({ icon, label, onPress, selected = false, danger = false, disabled = false, size = 52 }: {
  icon: IconName; label: string; onPress: () => void; selected?: boolean; danger?: boolean; disabled?: boolean; size?: number;
}) {
  return <Tap onPress={onPress} disabled={disabled} accessibilityRole="button" accessibilityLabel={label} accessibilityState={{ selected, disabled }}
    style={[styles.round, { width: size, height: size, borderRadius: size / 2 }, selected && { backgroundColor: colors.navyDeep }, danger && { backgroundColor: colors.dangerSoft }, disabled && { opacity: 0.5 }]}>
    <Icon name={icon} size={Math.round(size * 0.4)} color={selected ? colors.white : danger ? colors.danger : colors.navy} />
  </Tap>;
}

/** One rolling wave. One period is exactly `width` wide and is drawn twice, so the roll loops without a seam. */
function WaveLayer({ width, height, top, amp, color, opacity, ms, reverse = false }: {
  width: number; height: number; top: number; amp: number; color: string; opacity: number; ms: number | null; reverse?: boolean;
}) {
  const roll = useLoop(ms, false);
  const shift = roll.interpolate({ inputRange: [0, 1], outputRange: reverse ? [-width, 0] : [0, -width] });
  const w = width;
  const d = `M0 ${top} C ${w * 0.22} ${top - amp}, ${w * 0.3} ${top - amp}, ${w * 0.5} ${top} S ${w * 0.8} ${top + amp}, ${w} ${top}`
    + ` C ${w * 1.22} ${top - amp}, ${w * 1.3} ${top - amp}, ${w * 1.5} ${top} S ${w * 1.8} ${top + amp}, ${w * 2} ${top} L ${w * 2} ${height} L 0 ${height} Z`;
  return <Animated.View style={{ position: "absolute", left: 0, bottom: 0, width: w * 2, height, transform: [{ translateX: shift }] }}>
    <Svg width={w * 2} height={height}><Path d={d} fill={color} opacity={opacity} /></Svg>
  </Animated.View>;
}

/** Three blue waves along the bottom of the call card, each at its own pace. They rise and roll faster while Fori speaks. */
function CallWave({ width, speaking }: { width: number; speaking: boolean }) {
  const reduced = useReducedMotion();
  const [lift] = useState(() => new Animated.Value(0));
  useEffect(() => {
    const a = Animated.timing(lift, { toValue: speaking ? 1 : 0, duration: 520, easing: Easing.out(Easing.cubic), useNativeDriver: true });
    a.start();
    return () => a.stop();
  }, [lift, speaking]);
  const rise = lift.interpolate({ inputRange: [0, 1], outputRange: [16, 0] });
  const pace = (calm: number) => reduced ? null : speaking ? Math.round(calm * 0.42) : calm;
  const h = 132;
  return <Animated.View pointerEvents="none" style={{ position: "absolute", left: 0, right: 0, bottom: 0, height: h, transform: [{ translateY: rise }] }}>
    <WaveLayer width={width} height={h} top={40} amp={13} color={colors.primaryPale} opacity={0.75} ms={pace(9000)} />
    <WaveLayer width={width} height={h} top={62} amp={10} color={colors.primaryMuted} opacity={0.7} ms={pace(7000)} reverse />
    <WaveLayer width={width} height={h} top={86} amp={8} color={colors.primary} opacity={0.92} ms={pace(5200)} />
  </Animated.View>;
}

/** A small pill with a breathing dot: what the call is doing right now. */
function CallStatus({ label, active }: { label: string; active: boolean }) {
  const reduced = useReducedMotion();
  const beat = useLoop(active && !reduced ? 1200 : null);
  const ring = beat.interpolate({ inputRange: [0, 1], outputRange: [1, 2.2] });
  const fade = beat.interpolate({ inputRange: [0, 1], outputRange: [0.5, 0] });
  return <View style={styles.status} accessibilityLiveRegion="polite">
    <View style={styles.statusDotBox}>
      {active ? <Animated.View style={[styles.statusDot, { position: "absolute", opacity: fade, transform: [{ scale: ring }] }]} /> : null}
      <View style={styles.statusDot} />
    </View>
    <T size={14} weight="semibold" color={colors.navy}>{label}</T>
  </View>;
}

export function ForiCallStage({ state, speaking, caption, onEnd, onClose, onPrivacy, onMute, muted, captions, onCaptions }: {
  state: string; speaking: boolean; caption: string; onEnd: () => void; onPrivacy: () => void;
  onClose?: () => void;
  onMute?: () => void; muted: boolean; captions: boolean; onCaptions: () => void;
}) {
  const insets = useSafeAreaInsets();
  const [cardWidth, setCardWidth] = useState(0);
  const [seconds, setSeconds] = useState(0);
  const live = state === "live";
  useEffect(() => {
    if (!live) return;
    const began = Date.now();
    const tick = setInterval(() => setSeconds(Math.floor((Date.now() - began) / 1000)), 1000);
    return () => clearInterval(tick);
  }, [live]);
  const label = state === "ending" ? t("chat.call.ending") : state === "starting" ? t("chat.call.connecting") : speaking ? t("chat.call.speaking") : t("experience.callListening");
  const pose: ForiPose = state === "starting" ? "wave" : speaking ? "point" : "wait";
  return <View style={[styles.call, { paddingTop: insets.top + 10, paddingBottom: insets.bottom + 14 }]}>
    <SoftBackground />
    <View style={styles.callTop}>
      <View>
        <T size={20} weight="semibold" tracking={-0.02}>Fori</T>
        <T size={13} color={colors.muted} style={{ marginTop: 2 }}>{live ? callClock(seconds) : " "}</T>
      </View>
      <View style={{ flexDirection: "row", alignItems: "center", gap: 8 }}>
        <View style={styles.live}><View style={styles.liveDot} /><T size={12} weight="semibold" tracking={0.08} color={colors.primary}>{t("experience.voiceCall")}</T></View>
        {onClose ? <Tap onPress={onClose} accessibilityRole="button" accessibilityLabel={t("chat.menuClose")} style={{ width: 48, height: 48, borderRadius: 24, alignItems: "center", justifyContent: "center", backgroundColor: colors.white }}>
          <Icon name="close" size={22} />
        </Tap> : null}
      </View>
    </View>
    <View style={styles.callCard} onLayout={e => setCardWidth(e.nativeEvent.layout.width)}>
      <LinearGradient colors={["#FFFFFF", "#F6F9FF", "#EDF3FF"]} locations={[0, 0.6, 1]} style={StyleSheet.absoluteFill} />
      <View style={styles.callCenter}>
        <CallStatus label={label} active={state !== "ending"} />
        <ForiGlow pose={pose} size={150} pulse={speaking} float label={label} />
        {captions ? <ScrollView style={styles.caption} contentContainerStyle={{ paddingBottom: 8 }}>
          {caption
            ? <T size={21} weight="medium" lh={1.4} tracking={-0.01} align="center">{caption}</T>
            : <T size={15} lh={1.55} align="center" color={colors.muted}>{t("experience.captionHint")}</T>}
        </ScrollView> : null}
      </View>
      {cardWidth > 0 ? <CallWave width={cardWidth} speaking={speaking} /> : null}
      <View style={styles.controls}>
        <RoundButton icon="dots" label={t("experience.privacyTitle")} onPress={onPrivacy} />
        <RoundButton icon="captions" label={t("experience.captions")} selected={captions} onPress={onCaptions} />
        <RoundButton icon={muted ? "micOff" : "mic"} label={muted ? t("experience.unmute") : t("experience.mute")} selected={muted} disabled={!onMute} onPress={() => onMute?.()} />
        <RoundButton icon="close" label={t("chat.call.end")} disabled={state === "ending"} onPress={onEnd} />
      </View>
    </View>
    <T size={12} color={colors.muted} align="center" style={{ marginTop: 14 }}>{t("experience.voicePrivacy")}</T>
  </View>;
}

/* ───────────── Helpers ───────────── */

/** A 0→1 loop (`bounce`: 0→1→0). `ms = null` keeps it still at 0. */
function useLoop(ms: number | null, bounce = true): Animated.Value {
  const [value] = useState(() => new Animated.Value(0));
  useEffect(() => {
    value.setValue(0);
    if (ms === null) return;
    const ease = Easing.inOut(Easing.sin);
    const animation = Animated.loop(bounce
      ? Animated.sequence([
        Animated.timing(value, { toValue: 1, duration: ms / 2, easing: ease, useNativeDriver: true }),
        Animated.timing(value, { toValue: 0, duration: ms / 2, easing: ease, useNativeDriver: true }),
      ])
      : Animated.timing(value, { toValue: 1, duration: ms, easing: Easing.linear, useNativeDriver: true }));
    animation.start();
    return () => animation.stop();
  }, [bounce, ms, value]);
  return value;
}

const styles = StyleSheet.create({
  flex: { flex: 1 },
  center: { alignItems: "center", justifyContent: "center" },
  heroTop: { flexDirection: "row", alignItems: "center", justifyContent: "space-between" },
  heroClose: { width: 40, height: 40, borderRadius: 20, alignItems: "center", justifyContent: "center", backgroundColor: "rgba(255,255,255,0.16)", borderWidth: 1, borderColor: "rgba(255,255,255,0.32)" },
  heroBody: { flexGrow: 1, justifyContent: "space-between", paddingTop: 12 },
  heroText: { paddingTop: 32, paddingHorizontal: 2 },
  italic: { fontFamily: "Inter_700Bold_Italic" },
  sticker: { alignItems: "center", justifyContent: "center", borderWidth: 6, borderColor: colors.white, boxShadow: "0px 20px 44px rgba(4, 16, 110, 0.45)" },
  heroButton: { height: 56, borderRadius: 28, flexDirection: "row", gap: 10, alignItems: "center", justifyContent: "center", paddingHorizontal: 20 },
  heroSolid: { backgroundColor: colors.white, boxShadow: "0px 10px 24px rgba(6, 26, 110, 0.30)" },
  heroGlass: { backgroundColor: "rgba(255,255,255,0.14)", borderWidth: 1, borderColor: "rgba(255,255,255,0.55)" },
  softClose: { width: 48, height: 48, borderRadius: 24, alignItems: "center", justifyContent: "center", backgroundColor: "rgba(255,255,255,0.92)", boxShadow: "0px 6px 18px rgba(31, 63, 122, 0.14)" },
  softButton: { height: 58, borderRadius: 29, alignItems: "center", justifyContent: "center", backgroundColor: soft.button },
  typing: { flexDirection: "row", gap: 5, alignSelf: "flex-start", paddingHorizontal: 18, paddingVertical: 15, borderRadius: 22, backgroundColor: "#F1F3F6" },
  dotsRow: { flexDirection: "row", gap: 7 },
  typingDot: { width: 8, height: 8, borderRadius: 4, backgroundColor: colors.ink3 },
  round: { backgroundColor: "rgba(255,255,255,0.9)", borderWidth: 1, borderColor: colors.white, justifyContent: "center", alignItems: "center", boxShadow: "0px 6px 16px rgba(20, 48, 120, 0.16)" },
  call: { position: "absolute", top: 0, bottom: 0, left: 0, right: 0, zIndex: 10, paddingHorizontal: 18 },
  callTop: { flexDirection: "row", alignItems: "center", justifyContent: "space-between", paddingHorizontal: 6, marginBottom: 14 },
  live: { flexDirection: "row", alignItems: "center", gap: 7, paddingHorizontal: 12, paddingVertical: 7, borderRadius: 16, backgroundColor: "rgba(255,255,255,0.8)" },
  liveDot: { width: 7, height: 7, borderRadius: 4, backgroundColor: colors.primary },
  callCard: { flex: 1, borderRadius: 40, borderCurve: "continuous", overflow: "hidden", backgroundColor: "#F8FAFF", boxShadow: "0px 18px 44px rgba(31, 63, 122, 0.16)" },
  callCenter: { flex: 1, alignItems: "center", justifyContent: "center", paddingBottom: 132, paddingTop: 24 },
  caption: { marginTop: 6, maxHeight: 150, flexGrow: 0, width: "100%", paddingHorizontal: 26 },
  controls: { position: "absolute", left: 0, right: 0, bottom: 54, flexDirection: "row", justifyContent: "center", gap: 16 },
  status: { flexDirection: "row", alignItems: "center", gap: 10, paddingHorizontal: 16, paddingVertical: 9, borderRadius: 20, backgroundColor: "rgba(255,255,255,0.9)", boxShadow: "0px 4px 14px rgba(31, 63, 122, 0.10)" },
  statusDotBox: { width: 10, height: 10, alignItems: "center", justifyContent: "center" },
  statusDot: { width: 8, height: 8, borderRadius: 4, backgroundColor: colors.primary },
});
