#!/usr/bin/env node
// Configures an Auth0 tenant for Fortis sign-in (ADR 0014): Google and email/password through Auth0 Universal Login.
// Safe to run again: it finds what exists by name and only creates or updates what is missing or different.
//
// It sets up:
//   1. the API "Fortis API" (the token audience), RS256;
//   2. the Native application "Fortis (mobile)": Authorization Code + PKCE, no client secret,
//      callback ma.fortis.app://sign-up;
//   3. the database connection and the Google connection, both enabled for that application only
//      (if the tenant has no Google connection, one is created with Auth0's development keys: fine for
//      testing, replace them with your own Google OAuth client before launch);
//   4. the Post Login Action in post-login-action.js, deployed and bound to the post-login trigger.
//
// Run from the repository root (Node 22+):
//   node --env-file=.env infra/auth0/setup-tenant.mjs             configure the tenant
//   node --env-file=.env infra/auth0/setup-tenant.mjs --dry-run   only print what it would do (no Auth0 calls)
//
// Reads (never prints) from the environment:
//   AUTH0_DOMAIN                      the tenant, e.g. fortis-dev.eu.auth0.com (no custom domains: ADR 0014)
//   AUTH0_MANAGEMENT_CLIENT_ID        a Machine-to-Machine app authorized for the Auth0 Management API
//   AUTH0_MANAGEMENT_CLIENT_SECRET    its secret. Only for this script; never in the app or the backend.
// Optional:
//   FORTIS_OIDC_AUDIENCE              the API identifier (default https://api.fortis.app). Any URL-like string;
//                                     Auth0 never calls it.
//
// At the end it prints the issuer, audience and client id for .env (backend) and mobile/.env (app).

import { readFile } from "node:fs/promises";

const dryRun = process.argv.includes("--dry-run");
const CALLBACK = "ma.fortis.app://sign-up";
const API_NAME = "Fortis API";
const APP_NAME = "Fortis (mobile)";
const ACTION_NAME = "fortis-access-token-claims";
const DATABASE_CONNECTION = "Username-Password-Authentication";
const GOOGLE_CONNECTION = "google-oauth2";
const ACTION_RUNTIME = "node22";

function need(name) {
  const value = process.env[name]?.trim();
  if (!value) {
    console.error(`Missing ${name}. Put it in .env (see infra/auth0/README.md).`);
    process.exit(1);
  }
  return value;
}

// The tenant root only, as the app and the backend require (src/features/account/oidcConfig.ts).
const domain = need("AUTH0_DOMAIN").replace(/^https?:\/\//i, "").replace(/\/+$/, "").toLowerCase();
if (!/^([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\.)+auth0\.com$/.test(domain)) {
  console.error("AUTH0_DOMAIN must be the tenant's *.auth0.com domain, e.g. fortis-dev.eu.auth0.com (custom domains are not supported).");
  process.exit(1);
}
const audience = process.env.FORTIS_OIDC_AUDIENCE?.trim() || "https://api.fortis.app";
const actionCode = await readFile(new URL("./post-login-action.js", import.meta.url), "utf8");

const apiSpec = {
  name: API_NAME,
  signing_alg: "RS256",
  token_dialect: "access_token",
  allow_offline_access: false,
  skip_consent_for_verifiable_first_party_clients: true,
};
const appSpec = {
  name: APP_NAME,
  app_type: "native",
  callbacks: [CALLBACK],
  allowed_logout_urls: [CALLBACK],
  grant_types: ["authorization_code"],
  token_endpoint_auth_method: "none",
  oidc_conformant: true,
  is_first_party: true,
  jwt_configuration: { alg: "RS256" },
};

if (dryRun) {
  console.log(`Dry run for tenant ${domain}. Nothing is sent to Auth0.`);
  console.log("API:", JSON.stringify({ ...apiSpec, identifier: audience }, null, 2));
  console.log("Native application:", JSON.stringify(appSpec, null, 2));
  console.log(`Connections enabled for the application: ${DATABASE_CONNECTION}, ${GOOGLE_CONNECTION}`);
  console.log(`Post Login Action ${ACTION_NAME} (${ACTION_RUNTIME}):\n${actionCode}`);
  process.exit(0);
}

const clientId = need("AUTH0_MANAGEMENT_CLIENT_ID");
const clientSecret = need("AUTH0_MANAGEMENT_CLIENT_SECRET");
const base = `https://${domain}/api/v2`;

/** One Management API call. Errors show Auth0's message (e.g. a missing scope), never a secret. */
async function call(method, path, body, token) {
  const response = await fetch(`${base}${path}`, {
    method,
    headers: { Authorization: `Bearer ${token}`, ...(body === undefined ? {} : { "Content-Type": "application/json" }) },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  const text = await response.text();
  const data = text ? JSON.parse(text) : null;
  if (!response.ok) {
    const error = new Error(`${method} ${path} → ${response.status}: ${data?.message ?? text}`);
    error.status = response.status;
    throw error;
  }
  return data;
}

async function managementToken() {
  const response = await fetch(`https://${domain}/oauth/token`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ grant_type: "client_credentials", client_id: clientId, client_secret: clientSecret, audience: `${base}/` }),
  });
  const data = await response.json().catch(() => ({}));
  if (!response.ok || !data.access_token) {
    throw new Error(`Could not get a Management API token (${response.status}: ${data.error_description ?? data.error ?? "no details"}). ` +
      "Check the M2M app's client id/secret and that it is authorized for the Auth0 Management API.");
  }
  return data.access_token;
}

/** Fields of `spec` whose value differs from `current` (arrays compared as sets). */
function differences(current, spec) {
  const same = (a, b) => Array.isArray(b)
    ? Array.isArray(a) && a.length === b.length && b.every(item => a.includes(item))
    : typeof b === "object" && b !== null ? Object.entries(b).every(([k, v]) => same(a?.[k], v)) : a === b;
  return Object.fromEntries(Object.entries(spec).filter(([key, value]) => !same(current?.[key], value)));
}

const sleep = ms => new Promise(resolve => setTimeout(resolve, ms));

async function ensureApi(token) {
  const servers = await call("GET", "/resource-servers?per_page=100", undefined, token);
  const existing = servers.find(server => server.identifier === audience);
  if (!existing) {
    await call("POST", "/resource-servers", { ...apiSpec, identifier: audience }, token);
    return "created";
  }
  const change = differences(existing, apiSpec);
  if (Object.keys(change).length === 0) return "already correct";
  await call("PATCH", `/resource-servers/${existing.id}`, change, token);
  return `updated (${Object.keys(change).join(", ")})`;
}

async function ensureApp(token) {
  const clients = await call("GET", "/clients?per_page=100&is_global=false", undefined, token);
  const existing = clients.find(client => client.name === APP_NAME);
  if (!existing) {
    const created = await call("POST", "/clients", appSpec, token);
    return { id: created.client_id, state: "created" };
  }
  if (existing.app_type !== "native") {
    throw new Error(`An application named "${APP_NAME}" exists but is "${existing.app_type}", not native. Rename or delete it in Auth0.`);
  }
  const { app_type: _type, ...updatable } = appSpec;
  const change = differences(existing, updatable);
  if (Object.keys(change).length === 0) return { id: existing.client_id, state: "already correct" };
  await call("PATCH", `/clients/${existing.client_id}`, change, token);
  return { id: existing.client_id, state: `updated (${Object.keys(change).join(", ")})` };
}

async function findConnection(token, name, strategy) {
  const list = await call("GET", `/connections?strategy=${strategy}&per_page=100`, undefined, token);
  return list.find(connection => connection.name === name);
}

/** Turns the connection on for the app. Uses the per-client endpoint; falls back to enabled_clients on older tenants. */
async function enableConnection(token, connection, appId) {
  try {
    await call("PATCH", `/connections/${connection.id}/clients`, [{ client_id: appId, status: true }], token);
  } catch (error) {
    if (error.status !== 404 && error.status !== 400) throw error;
    const enabled = connection.enabled_clients ?? [];
    if (!enabled.includes(appId)) await call("PATCH", `/connections/${connection.id}`, { enabled_clients: [...enabled, appId] }, token);
  }
}

async function ensureConnections(token, appId) {
  const states = [];
  const database = await findConnection(token, DATABASE_CONNECTION, "auth0");
  if (!database) {
    throw new Error(`The tenant has no "${DATABASE_CONNECTION}" database connection. Create it in Auth0 (Authentication → Database).`);
  }
  await enableConnection(token, database, appId);
  states.push(`${DATABASE_CONNECTION}: enabled`);

  let google = await findConnection(token, GOOGLE_CONNECTION, "google-oauth2");
  if (!google) {
    // No client_id/secret = Auth0 development keys (testing only; Auth0 shows a warning on the login page).
    google = await call("POST", "/connections", { name: GOOGLE_CONNECTION, strategy: "google-oauth2", options: { email: true, profile: true } }, token);
    states.push(`${GOOGLE_CONNECTION}: created with Auth0 development keys (testing only)`);
  }
  await enableConnection(token, google, appId);
  const ownKeys = Boolean(google.options?.client_id);
  states.push(`${GOOGLE_CONNECTION}: enabled${ownKeys ? "" : " (Auth0 development keys: replace before launch)"}`);
  return states;
}

async function waitUntilBuilt(token, id) {
  for (let attempt = 0; attempt < 30; attempt++) {
    const action = await call("GET", `/actions/actions/${id}`, undefined, token);
    if (action.status === "built") return;
    if (action.status === "failed") throw new Error(`Auth0 could not build the action ${ACTION_NAME}.`);
    await sleep(1000);
  }
  throw new Error(`The action ${ACTION_NAME} was not built after 30 s; run the script again.`);
}

async function ensureAction(token) {
  const { actions = [] } = await call("GET", `/actions/actions?actionName=${encodeURIComponent(ACTION_NAME)}`, undefined, token);
  let action = actions.find(candidate => candidate.name === ACTION_NAME);
  let state = "already correct";
  if (!action) {
    action = await call("POST", "/actions/actions", {
      name: ACTION_NAME, supported_triggers: [{ id: "post-login", version: "v3" }], code: actionCode, runtime: ACTION_RUNTIME,
    }, token);
    state = "created";
  } else if (action.code !== actionCode || action.runtime !== ACTION_RUNTIME) {
    action = await call("PATCH", `/actions/actions/${action.id}`, { code: actionCode, runtime: ACTION_RUNTIME }, token);
    state = "updated";
  }
  // Deploy only when the saved code is not the deployed one (a fresh or changed action).
  if (state !== "already correct" || !action.deployed_version || action.deployed_version.code !== actionCode) {
    await waitUntilBuilt(token, action.id);
    await call("POST", `/actions/actions/${action.id}/deploy`, undefined, token);
    state += ", deployed";
  }

  // Bind it to post-login, keeping every other action the tenant already runs (same order, ours last).
  const { bindings = [] } = await call("GET", "/actions/triggers/post-login/bindings", undefined, token);
  if (!bindings.some(binding => binding.action?.id === action.id)) {
    const kept = bindings.map(binding => ({ ref: { type: "action_id", value: binding.action.id }, display_name: binding.display_name }));
    await call("PATCH", "/actions/triggers/post-login/bindings",
      { bindings: [...kept, { ref: { type: "action_id", value: action.id }, display_name: ACTION_NAME }] }, token);
    state += ", bound to post-login";
  }
  return state;
}

try {
  const token = await managementToken();
  console.log(`Tenant ${domain}`);
  console.log(`- API ${audience}: ${await ensureApi(token)}`);
  const app = await ensureApp(token);
  console.log(`- Native application "${APP_NAME}": ${app.state}`);
  for (const line of await ensureConnections(token, app.id)) console.log(`- ${line}`);
  console.log(`- Post Login Action ${ACTION_NAME}: ${await ensureAction(token)}`);
  const issuer = `https://${domain}/`;
  console.log(`
Done. Put these in .env (backend; run it with the "oidc" Spring profile):
FORTIS_OIDC_ISSUER=${issuer}
FORTIS_OIDC_AUDIENCE=${audience}
FORTIS_OIDC_CLIENT_ID=${app.id}

and in mobile/.env (the app; restart Metro after changing it):
EXPO_PUBLIC_OIDC_ISSUER=${issuer}
EXPO_PUBLIC_OIDC_AUDIENCE=${audience}
EXPO_PUBLIC_OIDC_CLIENT_ID=${app.id}

None of these is a secret. The Management client secret is only for this script.`);
} catch (error) {
  console.error(`Auth0 setup stopped: ${error.message}`);
  process.exit(1);
}
