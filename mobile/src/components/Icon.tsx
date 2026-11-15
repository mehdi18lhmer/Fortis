// Line icons — the exact 24×24 paths used in the design.
import { I18nManager } from "react-native";
import Svg, { Circle, Path, Rect } from "react-native-svg";
import { colors } from "../theme";

type Shape =
  | { d: string }
  | { circle: [cx: number, cy: number, r: number] }
  | { rect: [x: number, y: number, w: number, h: number, rx: number] };

const ICONS = {
  bell: [{ d: "M6 8a6 6 0 1 1 12 0c0 7 3 9 3 9H3s3-2 3-9" }, { d: "M10.3 21a1.94 1.94 0 0 0 3.4 0" }],
  check: [{ d: "m5 12 5 5 9-10" }],
  checkDouble: [{ d: "m2 12 5 5 9-10M12 16l1 1 9-10" }],
  calendar: [{ rect: [3, 5, 18, 16, 2] }, { d: "M3 10h18M8 3v4M16 3v4" }],
  arrowRight: [{ d: "M5 12h14M13 6l6 6-6 6" }],
  arrowLeft: [{ d: "M19 12H5M11 6l-6 6 6 6" }],
  arrowUpRight: [{ d: "M7 17 17 7M8 7h9v9" }],
  sparkle: [{ d: "M12 3v4M12 17v4M3 12h4M17 12h4M6 6l2.5 2.5M15.5 15.5 18 18M6 18l2.5-2.5M15.5 8.5 18 6" }],
  mail: [{ rect: [3, 5, 18, 14, 2] }, { d: "m3 7 9 6 9-6" }],
  file: [{ d: "M14 3H6v18h12V7z" }, { d: "M14 3v4h4" }],
  phone: [{ rect: [7, 2, 10, 20, 2] }, { d: "M11 18h2" }],
  desktop: [{ rect: [2, 4, 20, 13, 2] }, { d: "M8 21h8M12 17v4" }],
  user: [{ circle: [12, 8, 4] }, { d: "M4 21a8 8 0 0 1 16 0" }],
  search: [{ circle: [11, 11, 7] }, { d: "m20 20-3.5-3.5" }],
  eye: [{ d: "M2 12s3.5-7 10-7 10 7 10 7-3.5 7-10 7S2 12 2 12z" }, { circle: [12, 12, 3] }],
  eyeOff: [{ d: "M10.6 5.1A10.9 10.9 0 0 1 12 5c6.5 0 10 7 10 7a17.6 17.6 0 0 1-3.2 4.2M6.6 6.6C3.9 8.4 2 12 2 12s3.5 7 10 7a9.7 9.7 0 0 0 4.8-1.3M9.9 9.9a3 3 0 0 0 4.2 4.2M3 3l18 18" }],
  chevronDown: [{ d: "m6 9 6 6 6-6" }],
  chevronRight: [{ d: "m9 6 6 6-6 6" }],
  plus: [{ d: "M12 5v14M5 12h14" }],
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
  pause: [{ d: "M9 5v14M15 5v14" }],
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
  const flip = I18nManager.isRTL && DIRECTIONAL.has(name);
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
