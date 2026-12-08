// Design tokens — taken 1:1 from "Fortis App — UI UX" (the source design).
// Every screen reads from here; no hardcoded colors in screens.

export const colors = {
  // Brand blue
  primary: "#1F6FEB",
  primaryPressed: "#1550B8",
  primaryTop: "#3A82F6",
  primaryBottom: "#1A62E0",
  primarySoft: "#EAF2FF",
  primaryTint: "#E8F0FE",
  primaryFill: "#DCE8FD",
  primaryMuted: "#6FA6FF",
  primaryPale: "#B7D2FF",
  navy: "#1E3F7A",
  navyDeep: "#0F2F7A",
  // Official Fortis logo colours (same as the website mark).
  brandNavy: "#0B1F4F",
  brandBlue: "#1F63F0",

  // Neutrals
  ink: "#111827",
  ink2: "#374151",
  ink3: "#4B5563",
  muted: "#6B7280",
  slate: "#334155",
  line: "#EEF1F6",
  border: "#E5E7EB",
  track: "#EEF2F8",
  barIdle: "#E5ECF8",
  dotIdle: "#D1D9E6",
  fieldBg: "#F9FAFB",
  chipMuted: "#F3F4F6",
  canvas: "#F5F7FB",
  white: "#FFFFFF",

  // Status
  warning: "#F59E0B",
  danger: "#B42318",
  dangerSoft: "#FDECEC",
  dangerIcon: "#DC2626",
  notify: "#FB923C",
} as const;

export const gradients = {
  /** Primary buttons, FAB, accent tiles. */
  primary: [colors.primaryTop, colors.primaryBottom] as const,
  /** AI card and the current month bar. */
  ai: ["#4A8DF8", colors.primaryBottom] as const,
  /** Avatar. */
  avatar: [colors.primaryBottom, colors.navyDeep] as const,
  /** Soft sky behind the header of inner screens. */
  sky: { colors: ["#8DBEFF", "#CFE2FF", "rgba(245,247,251,0)"] as const, locations: [0, 0.42, 1] as const },
  /** Deep sky behind Home. */
  homeSky: { colors: ["#1854A8", "#3A7AC8", "#76AAE4"] as const, locations: [0, 0.55, 1] as const },
  /** Fade that sits behind bottom action bars. */
  bottomFade: { colors: ["rgba(245,247,251,0)", colors.canvas] as const, locations: [0, 0.55] as const },
} as const;

/** Distinct spend categories, shared by each chart segment and its legend. */
export const spendChartColors = ["#EF4444", "#087CFA", "#16A36A", "#F59E0B", "#8B5CF6", "#06A6B8"] as const;

export const radius = { sm: 9, md: 12, lg: 16, xl: 20, card: 24, pill: 999 } as const;

export const shadow = {
  card: "0px 2px 8px rgba(17, 24, 39, 0.03)",
  raised: "0px 2px 10px rgba(17, 24, 39, 0.08)",
  float: "0px 10px 22px rgba(17, 24, 39, 0.14)",
  hero: "0px 10px 28px rgba(17, 24, 39, 0.10)",
  primary: "0px 10px 24px rgba(31, 111, 235, 0.30)",
  fab: "0px 12px 24px rgba(31, 111, 235, 0.45)",
  soft: "0px 4px 14px rgba(17, 24, 39, 0.06)",
  knob: "0px 1px 3px rgba(17, 24, 39, 0.20)",
} as const;

export const fonts = {
  regular: "Inter_400Regular",
  medium: "Inter_500Medium",
  semibold: "Inter_600SemiBold",
  bold: "Inter_700Bold",
} as const;

export type FontWeight = keyof typeof fonts;

/** Horizontal page padding used by every screen in the design. */
export const PAGE_X = 20;

/** Height of the bottom tab bar above the home indicator. */
export const TAB_BAR_BASE = 66;

/** Motion — the design's `fPop` / `fBob` / `fKb` keyframes. */
export const motion = {
  popMs: 700,
  bobMs: 5000,
  kenBurnsMs: 9000,
} as const;
