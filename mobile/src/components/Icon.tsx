// Line icons — the exact 24×24 paths used in the design.
import Svg, { Circle, Path, Rect } from "react-native-svg";
import { isRtlLanguage, useLanguage } from "../i18n";
import { colors } from "../theme";

type Shape =
  | { d: string }
  | { circle: [cx: number, cy: number, r: number] }
  | { rect: [x: number, y: number, w: number, h: number, rx: number] };

const ICONS = {
  settings: [{ d: "M12 8a4 4 0 1 0 0 8 4 4 0 0 0 0-8z" }, { d: "m9 3 .7 2a8 8 0 0 1 4.6 0L15 3l3 1.7-.6 2a8 8 0 0 1 2.3 4l2.1.4v3.5l-2.1.4a8 8 0 0 1-2.3 4l.6 2-3 1.7-.7-2a8 8 0 0 1-4.6 0L9 22.7 6 21l.6-2a8 8 0 0 1-2.3-4l-2.1-.4v-3.5l2.1-.4a8 8 0 0 1 2.3-4l-.6-2L9 3z" }],
  bell: [{ d: "M6 8a6 6 0 1 1 12 0c0 7 3 9 3 9H3s3-2 3-9" }, { d: "M10.3 21a1.94 1.94 0 0 0 3.4 0" }],
  check: [{ d: "m5 12 5 5 9-10" }],
  checkDouble: [{ d: "m2 12 5 5 9-10M12 16l1 1 9-10" }],
  calendar: [{ rect: [3, 5, 18, 16, 2] }, { d: "M3 10h18M8 3v4M16 3v4" }],
  arrowRight: [{ d: "M5 12h14M13 6l6 6-6 6" }],
  arrowLeft: [{ d: "M19 12H5M11 6l-6 6 6 6" }],
  arrowUpRight: [{ d: "M7 17 17 7M8 7h9v9" }],
  arrowUp: [{ d: "M12 19V5M6 11l6-6 6 6" }],
  menu: [{ d: "M4 9h16M4 15h16" }],
  sparkle: [{ d: "M12 3v4M12 17v4M3 12h4M17 12h4M6 6l2.5 2.5M15.5 15.5 18 18M6 18l2.5-2.5M15.5 8.5 18 6" }],
  mail: [{ rect: [3, 5, 18, 14, 2] }, { d: "m3 7 9 6 9-6" }],
  file: [{ d: "M14 3H6v18h12V7z" }, { d: "M14 3v4h4" }],
  phone: [{ rect: [7, 2, 10, 20, 2] }, { d: "M11 18h2" }],
  call: [{ d: "M22 16.92v3a2 2 0 0 1-2.18 2 19.8 19.8 0 0 1-8.63-3.07 19.5 19.5 0 0 1-6-6 19.8 19.8 0 0 1-3.07-8.67A2 2 0 0 1 4.11 2h3a2 2 0 0 1 2 1.72c.13.96.36 1.9.7 2.81a2 2 0 0 1-.45 2.11L8.09 9.91a16 16 0 0 0 6 6l1.27-1.27a2 2 0 0 1 2.11-.45c.91.34 1.85.57 2.81.7A2 2 0 0 1 22 16.92z" }],
  desktop: [{ rect: [2, 4, 20, 13, 2] }, { d: "M8 21h8M12 17v4" }],
  user: [{ circle: [12, 8, 4] }, { d: "M4 21a8 8 0 0 1 16 0" }],
  search: [{ circle: [11, 11, 7] }, { d: "m20 20-3.5-3.5" }],
  eye: [{ d: "M2 12s3.5-7 10-7 10 7 10 7-3.5 7-10 7S2 12 2 12z" }, { circle: [12, 12, 3] }],
  eyeOff: [{ d: "M10.6 5.1A10.9 10.9 0 0 1 12 5c6.5 0 10 7 10 7a17.6 17.6 0 0 1-3.2 4.2M6.6 6.6C3.9 8.4 2 12 2 12s3.5 7 10 7a9.7 9.7 0 0 0 4.8-1.3M9.9 9.9a3 3 0 0 0 4.2 4.2M3 3l18 18" }],
  chevronDown: [{ d: "m6 9 6 6 6-6" }],
  chevronRight: [{ d: "m9 6 6 6-6 6" }],
  plus: [{ d: "M12 5v14M5 12h14" }],
  chat: [{ d: "M21 11.5a8.4 8.4 0 0 1-9 8.4 9 9 0 0 1-3.9-.9L3 20l1.2-4.1A8.1 8.1 0 0 1 3 11.5 8.5 8.5 0 0 1 12 3a8.5 8.5 0 0 1 9 8.5z" }, { d: "M8 10h8M8 14h5" }],
  captions: [{ rect: [2, 5, 20, 14, 3] }, { d: "M10 9a3 3 0 1 0 0 6M19 9a3 3 0 1 0 0 6" }],
  micOff: [{ d: "M9 9v3a3 3 0 0 0 5 2M9 5a3 3 0 0 1 6 1v5M5 11a7 7 0 0 0 12 5M19 11v2M12 18v3M9 21h6M3 3l18 18" }],
  mic: [{ d: "M12 3a3 3 0 0 0-3 3v6a3 3 0 0 0 6 0V6a3 3 0 0 0-3-3z" }, { d: "M19 11a7 7 0 0 1-14 0M12 18v3M9 21h6" }],
  speaker: [{ d: "M11 5 6 9H3v6h3l5 4V5z" }, { d: "M15.5 8.5a5 5 0 0 1 0 7M18.5 5.5a9 9 0 0 1 0 13" }],
  dots: [{ circle: [5, 12, 1.2] }, { circle: [12, 12, 1.2] }, { circle: [19, 12, 1.2] }],
  info: [{ circle: [12, 12, 9] }, { d: "M12 11v5M12 8h.01" }],
  share: [{ d: "M12 15V3M7 8l5-5 5 5" }, { d: "M5 12v7a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2v-7" }],
  wallet: [{ d: "M3 7a2 2 0 0 1 2-2h12v4" }, { rect: [3, 7, 18, 13, 2] }, { d: "M16 13h2" }],
  close: [{ d: "M6 6l12 12M18 6 6 18" }],
  sliders: [{ d: "M4 6h9M17 6h3M4 12h3M11 12h9M4 18h11M19 18h1" }, { circle: [15, 6, 2] }, { circle: [9, 12, 2] }, { circle: [17, 18, 2] }],
  clock: [{ circle: [12, 12, 9] }, { d: "M12 7v5l3 2" }],
  download: [{ d: "M12 4v12M7 11l5 5 5-5M4 20h16" }],
  trash: [{ d: "M4 7h16M10 11v6M14 11v6M6 7l1 13h10l1-13M9 7V4h6v3" }],
  home: [{ d: "M3 10.5 12 3l9 7.5V20a1 1 0 0 1-1 1h-5v-6H9v6H4a1 1 0 0 1-1-1z" }],
  subs: [{ rect: [3, 5, 18, 14, 3] }, { d: "M3 10h18" }],
  bulb: [{ d: "M9 18h6M10 21h4" }, { d: "M12 3a6 6 0 0 0-3.5 10.9V16h7v-2.1A6 6 0 0 0 12 3z" }],
  copy: [{ rect: [9, 9, 12, 12, 2] }, { d: "M5 15V5a2 2 0 0 1 2-2h10" }],
  shield: [{ d: "M12 3 5 6v5c0 4.4 2.9 8.3 7 9.9 4.1-1.6 7-5.5 7-9.9V6z" }],
  lock: [{ rect: [5, 11, 14, 10, 2] }, { d: "M8 11V8a4 4 0 0 1 8 0v3" }],
  pause: [{ d: "M9 5v14M15 5v14" }],
  // Spending categories (Setup 3 · "What do you pay for?")
  tv: [{ rect: [2, 6, 20, 13, 2] }, { d: "m8 2 4 4 4-4" }],
  music: [{ d: "M9 18V5l11-2v13" }, { circle: [6, 18, 3] }, { circle: [17, 16, 3] }],
  palette: [
    { d: "M12 3a9 9 0 1 0 0 18c1.1 0 1.7-.9 1.4-1.8-.4-1.1.4-2.2 1.6-2.2H17a4 4 0 0 0 4-4c0-5.5-4-10-9-10z" },
    { circle: [7.5, 10.5, 1] },
    { circle: [12, 7.5, 1] },
    { circle: [16.5, 10.5, 1] },
  ],
  gamepad: [{ rect: [2, 7, 20, 11, 4] }, { d: "M7 10.5v4M5 12.5h4M15 11h.01M18 14h.01" }],
  cloud: [{ d: "M7 18a5 5 0 1 1 .9-9.9A6 6 0 0 1 19 10a4 4 0 0 1-1 8z" }],
  dumbbell: [{ d: "M6.5 7v10M17.5 7v10M3.5 9.5v5M20.5 9.5v5M6.5 12h11" }],
  wifi: [{ d: "M2 9a15 15 0 0 1 20 0M5 12.5a10 10 0 0 1 14 0M8.5 16a5 5 0 0 1 7 0M12 19.5h.01" }],
  book: [{ d: "M4 19.5A2.5 2.5 0 0 1 6.5 17H20V3H6.5A2.5 2.5 0 0 0 4 5.5z" }, { d: "M4 19.5A2.5 2.5 0 0 0 6.5 22H20v-5" }],
  news: [{ rect: [3, 4, 18, 16, 2] }, { d: "M7 8h10M7 12h10M7 16h6" }],
  code: [{ d: "m8 8-4 4 4 4M16 8l4 4-4 4M14 5l-4 14" }],
} satisfies Record<string, Shape[]>;

export type IconName = keyof typeof ICONS;

/** Icons that point "forward/back" and must mirror in right-to-left layouts. */
const DIRECTIONAL: ReadonlySet<IconName> = new Set(["arrowRight", "arrowLeft", "chevronRight", "arrowUpRight"]);

export interface IconProps {
  name: IconName;
  size?: number;
  color?: string;
  strokeWidth?: number;
  fill?: string;
}

export function Icon({ name, size = 20, color = colors.ink, strokeWidth = 2, fill = "none" }: IconProps) {
  const language = useLanguage();
  const flip = isRtlLanguage(language) && DIRECTIONAL.has(name);
  return (
    <Svg
      width={size}
      height={size}
      viewBox="0 0 24 24"
      fill={fill}
      stroke={color}
      strokeWidth={strokeWidth}
      strokeLinecap="round"
      strokeLinejoin="round"
      style={flip ? { transform: [{ scaleX: -1 }] } : undefined}
      accessibilityElementsHidden
      importantForAccessibility="no-hide-descendants"
    >
      {(ICONS[name] as Shape[]).map((shape, i) => {
        if ("d" in shape) return <Path key={i} d={shape.d} />;
        if ("circle" in shape) return <Circle key={i} cx={shape.circle[0]} cy={shape.circle[1]} r={shape.circle[2]} />;
        const [x, y, width, height, rx] = shape.rect;
        return <Rect key={i} x={x} y={y} width={width} height={height} rx={rx} />;
      })}
    </Svg>
  );
}
