// The Gmail logo (Google's 2020 "M"), drawn with react-native-svg. Shown only where the app offers to
// connect a Gmail account, as Google's branding guidance expects for a "connect Gmail" entry point.
import Svg, { Path } from "react-native-svg";

/** `size` is the logo's width; its height follows the logo's 4:3 shape. */
export function GmailLogo({ size = 24 }: { size?: number }) {
  return (
    <Svg width={size} height={(size * 66) / 88} viewBox="52 42 88 66" accessibilityElementsHidden importantForAccessibility="no-hide-descendants">
      <Path fill="#4285F4" d="M58 108h14V74L52 59v43c0 3.32 2.69 6 6 6" />
      <Path fill="#34A853" d="M120 108h14c3.32 0 6-2.69 6-6V59l-20 15" />
      <Path fill="#FBBC04" d="M120 48v26l20-15v-8c0-7.42-8.47-11.65-14.4-7.2" />
      <Path fill="#EA4335" d="M72 74V48l24 18 24-18v26L96 92" />
      <Path fill="#C5221F" d="M52 51v8l20 15V48l-5.6-4.2c-5.94-4.45-14.4-.22-14.4 7.2" />
    </Svg>
  );
}
