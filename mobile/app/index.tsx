import { Redirect } from "expo-router";
// a redirect is a function send the user to another screen okay nouh 
// Every launch starts with onboarding until accounts exist (identity module, ARCHITECTURE.md §5).
// so every app should have a onboarding okay
export default function Index() {
  return <Redirect href="/onboarding" />;
}
