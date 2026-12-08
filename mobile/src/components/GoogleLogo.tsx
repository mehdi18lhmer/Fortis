import Svg, { Path } from "react-native-svg";
import { GOOGLE_LOGO_PATHS } from "../features/subscriptions/brandLogos";

/** Full-colour Google mark shared by the authentication buttons. */
export function GoogleLogo({ size = 22 }: { size?: number }) {
  return <Svg width={size} height={size} viewBox="0 0 24 24" accessibilityElementsHidden importantForAccessibility="no-hide-descendants">
    {GOOGLE_LOGO_PATHS.map((part, index) => <Path key={index} d={part.d} fill={part.fill} />)}
  </Svg>;
}
