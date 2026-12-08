// Where the app goes at launch and after signing in. One place, so every way in follows the same order:
//
//   splash → welcome → log in → connect your sources (Gmail, forwarding, uploads…) → Home
//
// Someone who is already signed in when the app opens goes straight to Home: the connect step belongs
// to the moment of logging in, and sources stay reachable later from Profile → Data sources.

export type SessionStatus = "loading" | "signedOut" | "signedIn";

/** Private tabs must wait for restored credentials and fail closed on storage errors. */
export function accountAccess(status: SessionStatus | "storageError"): "loading" | "allowed" | "signIn" | "retry" {
  if (status === "loading") return "loading";
  if (status === "storageError") return "retry";
  return status === "signedIn" ? "allowed" : "signIn";
}

/** Right after a successful log-in (password, Google or the developer login). */
export const AFTER_SIGN_IN = "/connect?from=signin" as const;

/** Where the app opens; null while the stored session is still being read (decide nothing yet). */
export function launchRoute(status: SessionStatus): "/home" | "/onboarding" | null {
  if (status === "loading") return null;
  return status === "signedIn" ? "/home" : "/onboarding";
}

/** Where the connect screen's main button leads, by how the person got there. */
export function afterConnect(from: string | undefined): "back" | "/home" | "/all-set" {
  if (from === "profile") return "back"; // managing sources later: return to Profile
  if (from === "signin") return "/home"; // logging in: straight on to Home
  return "/all-set"; // creating an account: the "You're all set" summary first
}
