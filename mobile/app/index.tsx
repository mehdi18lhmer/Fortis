import { Redirect } from "expo-router";

// Every launch starts with onboarding until accounts exist (identity module, ARCHITECTURE.md §5).
export default function Index() {
  return <Redirect href="/onboarding" />;
}
