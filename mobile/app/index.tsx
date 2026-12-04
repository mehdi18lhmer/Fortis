import { Redirect } from "expo-router";
import { useApiSession } from "../src/api/session";
import { launchRoute } from "../src/features/account/flow";

/** After the splash: Home if already signed in (any sign-in method), otherwise the welcome screen. */
export default function Index() {
  const { status } = useApiSession();
  const route = launchRoute(status);
  return route ? <Redirect href={route} /> : null;
}
