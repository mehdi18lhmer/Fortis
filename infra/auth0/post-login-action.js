// Auth0 Post Login Action "fortis-access-token-claims" (ADR 0014). infra/auth0/setup-tenant.mjs deploys this file.
// It runs for every login. It blocks email/password users who have not verified their email, and it adds two
// signed claims that the Fortis backend requires: without them Spring Security rejects the token (fails closed).
exports.onExecutePostLogin = async (event, api) => {
  const strategy = event.connection.strategy;
  const emailVerified = event.user.email_verified === true;
  if (strategy === "auth0" && !emailVerified) {
    api.access.deny("EMAIL_NOT_VERIFIED", "Verify your email address before signing in.");
    return;
  }
  api.accessToken.setCustomClaim("https://fortis.app/connection_strategy", strategy);
  api.accessToken.setCustomClaim("https://fortis.app/email_verified", emailVerified);
};
