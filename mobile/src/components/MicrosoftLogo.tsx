import Svg, { Path } from "react-native-svg";
import { BRAND_LOGOS } from "../features/subscriptions/brandLogos";

/** Microsoft account mark for the Outlook connection entry points. */
export function MicrosoftLogo({ size = 22 }: { size?: number }) {
  return <Svg width={size} height={size} viewBox="0 0 24 24" accessibilityElementsHidden importantForAccessibility="no-hide-descendants">
    {BRAND_LOGOS.microsoft!.paths!.map((part, index) => <Path key={index} d={part.d} fill={part.fill} />)}
  </Svg>;
}
