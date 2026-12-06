function auth0Issuer(value: string | undefined): string | undefined {
  if (!value) return undefined;
  const match = /^https:\/\/((?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+auth0\.com)\/?$/i.exec(value.trim());
  return match ? `https://${match[1].toLowerCase()}/` : undefined;
}

export const OIDC_ISSUER = auth0Issuer(process.env.EXPO_PUBLIC_OIDC_ISSUER);
export const OIDC_AUDIENCE = process.env.EXPO_PUBLIC_OIDC_AUDIENCE?.trim();
export const OIDC_CLIENT_ID = process.env.EXPO_PUBLIC_OIDC_CLIENT_ID?.trim();
export const OIDC_GOOGLE_CONNECTION = process.env.EXPO_PUBLIC_OIDC_GOOGLE_CONNECTION?.trim() || "google-oauth2";
export const OIDC_DATABASE_CONNECTION = process.env.EXPO_PUBLIC_OIDC_DATABASE_CONNECTION?.trim() || "Username-Password-Authentication";
export const GOOGLE_CALLBACK = "ma.fortis.app://sign-up";
