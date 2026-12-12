// Onboarding — 1 Discover · 2 Renewals · 3 Recommend (design screens 1–3).
// One swipeable pager; the dots and buttons stay put underneath it.
import { Image } from "expo-image";
import { LinearGradient } from "expo-linear-gradient";
import { useRouter } from "expo-router";
import { useRef, useState, type ReactNode } from "react";
import { Animated, StyleSheet, useWindowDimensions, View, type FlatListInstance, type NativeScrollEvent, type NativeSyntheticEvent } from "react-native";
import { useSafeAreaInsets } from "react-native-safe-area-context";
import { Logo } from "../src/components/Logo";
import { KenBurns, Pop } from "../src/components/Motion";
import { Tap } from "../src/components/Tap";
import { T } from "../src/components/Text";
import { LetterTile, LinkButton, PrimaryButton } from "../src/components/ui";
import { tileFor } from "../src/features/subscriptions/present";
import { t, useLanguage } from "../src/i18n";
import { colors, shadow } from "../src/theme";

const ART_W = 390;
const ART_H = 480;
const PAGES = ["discover", "renewals", "recommend"] as const;
/** Height kept for the title (2 lines) and body (3 lines) under the artwork. */
/** Room kept below the art for the logo, title and body. */
const COPY_RESERVE = 204;

/** App logos on the last page, on the 390×480 artboard. */
const APP_SPOTS: { merchant: string; name?: string; x: number; y: number; size: number }[] = [
  { merchant: "Netflix", x: 58, y: 74, size: 70 },
  { merchant: "YouTube", x: 266, y: 90, size: 56 },
  { merchant: "PlayStation", x: 166, y: 138, size: 58 },
  { merchant: "Figma", x: 38, y: 222, size: 56 },
  { merchant: "Spotify", x: 152, y: 254, size: 76 },
  { merchant: "Duolingo", x: 288, y: 222, size: 58 },
  { merchant: "Adobe", name: "Adobe Photoshop", x: 50, y: 354, size: 64 },
  { merchant: "Notion", x: 174, y: 386, size: 52 },
  { merchant: "Deezer", x: 276, y: 354, size: 60 },
];

/** The photo pages and how each photo is framed. */
const PHOTOS = {
  discover: { source: require("../assets/images/onboarding-discover.jpg"), position: { top: "70%", left: "50%" } },
  renewals: { source: require("../assets/images/onboarding-renewals.jpg"), position: { top: "12%", left: "50%" } },
} as const;

/** The design's illustrations are laid out on a 390×480 artboard; scale it to fit this screen. */
function Artboard({ children, width, height, background }: { children?: ReactNode; width: number; height: number; background?: ReactNode }) {
  const scale = Math.min(width / ART_W, height / ART_H);
  return (
    <View style={{ width, height: ART_H * scale, overflow: "visible" }}>
      {/* Full-bleed layer (page 1's photo) spans the whole screen width, unscaled. */}
      {background ? <View style={StyleSheet.absoluteFill}>{background}</View> : null}
      <View
        style={{
          position: "absolute",
          width: ART_W,
          height: ART_H,
          left: (width - ART_W) / 2,
          top: (ART_H * scale - ART_H) / 2,
          transform: [{ scale }],
        }}
      >
        {children}
      </View>
    </View>
  );
}

/** A floating illustration piece: pops in, then bobs. */
export default function Onboarding() {
  useLanguage();
  const router = useRouter();
  const { width, height } = useWindowDimensions();
  const insets = useSafeAreaInsets();
  const [page, setPage] = useState(0);
  const scrollX = useState(() => new Animated.Value(0))[0];
  const pager = useRef<FlatListInstance>(null);


  // The pager's real height, measured; the first guess only matters for one frame.
  const [listHeight, setListHeight] = useState(height - insets.bottom - 200);
  /** Photo pages run under the status bar; the last page starts below it. Art shrinks so the copy always fits. */
  const layoutFor = (index: number) => {
    const top = PAGES[index]! in PHOTOS ? 0 : Math.max(0, insets.top - 16);
    const art = Math.min(ART_H * (width / ART_W), Math.max(260, listHeight - top - COPY_RESERVE));
    return { top, art };
  };

  const goTo = (index: number) => pager.current?.scrollToIndex({ index, animated: true });
  const finish = () => router.push("/sign-up");

  const onMomentumEnd = (e: NativeSyntheticEvent<NativeScrollEvent>) => {
    const next = Math.round(e.nativeEvent.contentOffset.x / width);
    setPage(Math.min(PAGES.length - 1, Math.max(0, next)));
  };

  const renderArt = (key: (typeof PAGES)[number], index: number) => {
    const active = page === index;
    const artHeight = layoutFor(index).art;
    const photo = PHOTOS[key as keyof typeof PHOTOS];
    if (photo) {
      // Full-bleed photo under the status bar, fading into the white copy area (pages 1 and 2).
      return (
        <Artboard
          width={width}
          height={artHeight}
          background={
            <>
              <View style={[StyleSheet.absoluteFill, { overflow: "hidden" }]}>
                <KenBurns active={active} style={StyleSheet.absoluteFill}>
                  <Image
                    source={photo.source}
                    style={StyleSheet.absoluteFill}
                    contentFit="cover"
                    contentPosition={photo.position}
                    accessibilityLabel={t(`onboarding.${key}.photo`)}
                  />
                </KenBurns>
              </View>
              <LinearGradient colors={["rgba(255,255,255,0)", "rgba(255,255,255,0.2)", colors.white]} locations={[0, 0.6, 1]} style={styles.photoFade} pointerEvents="none" />
            </>
          }
        />
      );
    }
    return (
      <Artboard width={width} height={artHeight}>
        {/* Real app logos, evenly spread through the artwork without a usage card. */}
        {APP_SPOTS.map((spot) => {
          const size = spot.size * 1.25;
          const inset = (size - spot.size) / 2;
          return <LetterTile
            key={spot.merchant}
            {...tileFor({ merchant: spot.merchant, name: spot.name })}
            size={size}
            radius={Math.round(size * 0.3)}
            fontSize={Math.round(size * 0.37)}
            style={[styles.appTile, styles.spot, { left: spot.x - inset, top: spot.y - inset }]}
          />;
        })}
      </Artboard>
    );
  };

  const key = PAGES[page] ?? "discover";
  const last = page === PAGES.length - 1;

  return (
    <View style={styles.screen}>
      <Animated.FlatList
        ref={pager}
        data={PAGES}
        keyExtractor={(item) => item}
        extraData={page}
        horizontal
        pagingEnabled
        bounces={false}
        showsHorizontalScrollIndicator={false}
        onScroll={Animated.event([{ nativeEvent: { contentOffset: { x: scrollX } } }], { useNativeDriver: false })}
        scrollEventThrottle={16}
        onMomentumScrollEnd={onMomentumEnd}
        getItemLayout={(_, index) => ({ length: width, offset: width * index, index })}
        onLayout={(e) => setListHeight(e.nativeEvent.layout.height)}
        renderItem={({ item, index }) => (
          <View style={{ width, paddingTop: layoutFor(index).top }}>
            {renderArt(item, index)}
            <Pop delay={0.3} active={page === index} style={styles.copy}>
              <Logo size={15} style={styles.logo} />
              <T size={30} weight="bold" lh={1.15} tracking={-0.02} align="center" accessibilityRole="header">
                {t(`onboarding.${item}.title`)}
              </T>
              {item !== "recommend" ? <T size={15} lh={1.5} color={colors.ink3} align="center">
                {t(`onboarding.${item}.body`)}
              </T> : null}
            </Pop>
          </View>
        )}
      />

      <View style={[styles.footer, { paddingBottom: Math.max(insets.bottom, 16) }]}>
        <View style={styles.dots} accessibilityRole="progressbar" accessibilityValue={{ min: 1, max: PAGES.length, now: page + 1 }}>
          {PAGES.map((p, i) => (
            <Animated.View
              key={p}
              style={[
                styles.dot,
                {
                  width: scrollX.interpolate({ inputRange: [(i - 1) * width, i * width, (i + 1) * width], outputRange: [8, 22, 8], extrapolate: "clamp" }),
                  backgroundColor: scrollX.interpolate({
                    inputRange: [(i - 1) * width, i * width, (i + 1) * width],
                    outputRange: [colors.dotIdle, colors.primary, colors.dotIdle],
                    extrapolate: "clamp",
                  }),
                },
              ]}
            />
          ))}
        </View>
        <View style={styles.actions}>
          <PrimaryButton
            label={last ? t("onboarding.start") : t("common.next")}
            icon={last ? "arrowUpRight" : "arrowRight"}
            onPress={() => (last ? finish() : goTo(page + 1))}
          />
          {page === 0 ? (
            <LinkButton label={t("onboarding.haveAccount")} onPress={() => router.push("/sign-up?mode=login")} />
          ) : (
            <LinkButton label={t("common.back")} onPress={() => goTo(page - 1)} />
          )}
        </View>
      </View>

      {key !== "recommend" ? (
        <Tap onPress={finish} haptics="selection" style={[styles.skip, { top: insets.top + 12 }]} accessibilityLabel={t("common.skip")}>
          <T size={14} weight="semibold">{t("common.skip")}</T>
        </Tap>
      ) : null}
    </View>
  );
}

const styles = StyleSheet.create({
  screen: { flex: 1, backgroundColor: colors.white },
  photoFade: { position: "absolute", left: 0, right: 0, bottom: 0, height: 64 },
  appTile: { boxShadow: shadow.float },
  spot: { position: "absolute" },
  copy: { paddingTop: 4, paddingHorizontal: 30, gap: 10, alignItems: "center" },
  logo: { marginBottom: 2 },
  footer: { paddingTop: 22, gap: 24, backgroundColor: colors.white },
  dots: { flexDirection: "row", gap: 6, justifyContent: "center" },
  dot: { height: 8, borderRadius: 4 },
  actions: { paddingHorizontal: 56, gap: 8 },
  skip: {
    position: "absolute",
    right: 16,
    zIndex: 3,
    height: 36,
    paddingHorizontal: 14,
    borderRadius: 18,
    backgroundColor: "rgba(255,255,255,0.9)",
    justifyContent: "center",
    boxShadow: "0px 4px 12px rgba(17, 24, 39, 0.12)",
  },
});
