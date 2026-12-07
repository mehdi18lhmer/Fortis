// Dynamic layer over app.json (which stays the place for app settings). It only stops an EAS "preview" or
// "production" build that would ship without a reachable backend or sign-in: without these variables a release
// silently falls back to http://localhost:8080 (src/api/session.tsx) and has no sign-in (dev sign-in is __DEV__
// only), so the installed app could not reach Fortis. Local `expo start` / `expo run:*` are never checked.
// The check lives in this file because Expo's config loader compiles app.config.ts but not TS files it imports.
// It runs when FORTIS_RELEASE_PROFILE is set, which eas.json does in the "env" of each release profile: eas-cli
// passes that env both when it reads this config on your computer (so a bad build stops before upload) and on
// the EAS build machine. (eas-cli 28 does not set EAS_BUILD_PROFILE locally, so that one is not used.)
import type { ConfigContext, ExpoConfig } from "expo/config";

export const RELEASE_PROFILES = ["preview", "production"] as const;

export const REQUIRED_RELEASE_VARIABLES = [
  "EXPO_PUBLIC_API_URL",
  "EXPO_PUBLIC_OIDC_ISSUER",
  "EXPO_PUBLIC_OIDC_CLIENT_ID",
  "EXPO_PUBLIC_OIDC_AUDIENCE",
] as const;

type Env = Record<string, string | undefined>;

const LOCAL_HOST = /^(localhost|127\.\d+\.\d+\.\d+|0\.0\.0\.0|10\.0\.2\.2|\[::1\])$/i;
// Same rule as auth0Issuer() in src/features/account/oidcConfig.ts: the app ignores any other issuer.
const AUTH0_ISSUER = /^https:\/\/((?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+auth0\.com)\/?$/i;

export function isReleaseProfile(profile: string | undefined): boolean {
  return (RELEASE_PROFILES as readonly string[]).includes(profile ?? "");
}

/** What is wrong with this environment for a release build; empty when the build may go on. */
export function releaseProblems(env: Env): string[] {
  if (!isReleaseProfile(env.FORTIS_RELEASE_PROFILE)) return [];
  const value = (name: string) => env[name]?.trim() || undefined;
  const problems = REQUIRED_RELEASE_VARIABLES.filter(name => !value(name)).map(name => `${name} is not set`);

  const api = value("EXPO_PUBLIC_API_URL");
  if (api) {
    let url: URL | undefined;
    try { url = new URL(api); } catch { problems.push(`EXPO_PUBLIC_API_URL is not a valid address: ${api}`); }
    if (url && url.protocol !== "https:") problems.push(`EXPO_PUBLIC_API_URL must use https:// (got ${url.protocol}//)`);
    if (url && LOCAL_HOST.test(url.hostname)) problems.push(`EXPO_PUBLIC_API_URL points to this computer (${url.hostname}), which a phone cannot reach`);
  }

  const issuer = value("EXPO_PUBLIC_OIDC_ISSUER");
  if (issuer && !AUTH0_ISSUER.test(issuer)) {
    problems.push("EXPO_PUBLIC_OIDC_ISSUER must be the Auth0 tenant address, like https://your-tenant.eu.auth0.com/");
  }
  return problems;
}

export default ({ config }: ConfigContext): ExpoConfig => {
  const problems = releaseProblems(process.env);
  if (problems.length > 0) {
    throw new Error(
      `Fortis "${process.env.FORTIS_RELEASE_PROFILE}" build stopped — the app would not work on a phone:\n` +
      problems.map(problem => `  - ${problem}`).join("\n") +
      `\nSet them on expo.dev (fortissss/fortis → Environment variables, environment "${process.env.FORTIS_RELEASE_PROFILE}"). See mobile/README.md, "Releasing to the stores".`,
    );
  }
  return config as ExpoConfig;
};
