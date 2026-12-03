import { Redirect } from "expo-router";
import { useApiSession } from "../src/api/session";

export default function Index() {
  const { status, session } = useApiSession();
  if (status === "loading") return null;
  return <Redirect href={session?.kind === "oidc" ? "/home" : "/onboarding"} />;
}
