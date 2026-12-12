import { Children, isValidElement, type ReactElement, type ReactNode } from "react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { ApiSession } from "./client";
import type { useApiSession } from "./session";

const fixture = vi.hoisted(() => ({
  session: null as ApiSession | null,
  status: "signedIn",
  effects: [] as (() => void | (() => void))[],
  signOut: vi.fn<() => Promise<void>>(),
  retryStorage: vi.fn(),
  displayName: "Fortis User",
  contact: "",
  getItemAsync: vi.fn<(key: string) => Promise<string | null>>(),
  deleteItemAsync: vi.fn<(key: string) => Promise<void>>(),
  deleteAll: vi.fn(),
  deleteMyData: vi.fn<() => Promise<unknown>>(),
  alert: vi.fn<(title: string, body: string, buttons?: { onPress?: () => void }[]) => void>(),
  router: { replace: vi.fn(), push: vi.fn() },
}));

// Render the provider and screen functions in isolation, keeping their state and native calls observable.
vi.mock("react", async (getOriginal) => ({
  ...await getOriginal<typeof import("react")>(),
  useState: (initial: unknown) => {
    if (initial === "loading") return [fixture.status, (status: string) => { fixture.status = status; }];
    if (initial === null) return [fixture.session, (session: ApiSession | null) => { fixture.session = session; }];
    return [initial, vi.fn()];
  },
  useRef: (initial: unknown) => ({ current: initial === null ? fixture.session : initial }),
  // The profile screen reads the API session from context (main's signed-in account view).
  useContext: () => ({ status: fixture.status, session: fixture.session, signOut: fixture.signOut, retryStorage: fixture.retryStorage }),
  useEffect: (effect: () => void | (() => void)) => fixture.effects.push(effect),
  useCallback: (callback: unknown) => callback,
  useMemo: (factory: () => unknown) => factory(),
}));
vi.mock("expo-secure-store", () => ({
  getItemAsync: fixture.getItemAsync,
  deleteItemAsync: fixture.deleteItemAsync,
}));
vi.mock("expo-router", () => ({ useRouter: () => fixture.router, useFocusEffect: () => undefined }));
vi.mock("./useRemote", () => ({ useRemote: () => ({ data: null, reload: vi.fn() }) }));
vi.mock("../features/account-subscriptions/api", () => ({
  deleteMyData: fixture.deleteMyData, exportMyData: vi.fn(), fetchSubscriptions: vi.fn(),
}));
vi.mock("../features/account-subscriptions/accountHome", () => ({
  accountHomeSummary: vi.fn(), localToday: () => "2026-12-05", minorToDecimal: vi.fn(),
}));
vi.mock("../features/account-subscriptions/labels", () => ({ formatDecimal: () => "" }));
vi.mock("expo-constants", () => ({ default: {} }));
vi.mock("expo-linear-gradient", () => ({ LinearGradient: "LinearGradient" }));
vi.mock("react-native", () => ({
  Platform: { OS: "android" },
  Alert: { alert: fixture.alert },
  View: "View",
  ActivityIndicator: "ActivityIndicator",
  ScrollView: "ScrollView",
  StyleSheet: { create: (styles: unknown) => styles },
}));
vi.mock("react-native-safe-area-context", () => ({ useSafeAreaInsets: () => ({ top: 0 }) }));
vi.mock("../components/Icon", () => ({ Icon: "Icon" }));
vi.mock("../components/Logo", () => ({ Logo: "Logo" }));
vi.mock("../components/TabBar", () => ({ useTabBarSpace: () => 0 }));
vi.mock("../components/Tap", () => ({ Tap: "Tap", haptic: vi.fn() }));
vi.mock("../components/Text", () => ({ T: "Text" }));
vi.mock("../components/ui", () => ({
  Card: "Card", IconButton: "IconButton", ScreenHeader: "ScreenHeader", SkyBackground: "SkyBackground",
  StatusPill: "StatusPill", Tag: "Tag", Toggle: "Toggle", TopScrim: "TopScrim",
  PrimaryButton: "PrimaryButton", SecondaryButton: "SecondaryButton",
}));
vi.mock("../features/account/store", () => ({
  useAccount: () => ({ account: fixture.session, signOut: fixture.signOut }),
  useDisplayUser: () => ({ name: fixture.displayName, contact: fixture.contact }),
}));
vi.mock("../features/subscriptions/selectors", () => ({ totalMonthly: () => 0 }));
vi.mock("../features/subscriptions/store", () => ({
  useSubscriptions: () => ({
    state: { subscriptions: [], alerts: [], sources: {}, monitoringPaused: false },
    setPaused: vi.fn(),
    deleteAll: fixture.deleteAll,
  }),
}));
vi.mock("../i18n", () => ({ t: (key: string) => key, getLocale: () => "en", useLanguage: () => "en" }));
vi.mock("../lib/format", () => ({ formatMoney: () => "" }));
vi.mock("../theme", () => ({ colors: {}, gradients: {}, PAGE_X: 0, shadow: {} }));

const oidcKey = "fortis.oidc-session.v2";
const deletionError = new Error("SecureStore deletion failed");

async function providerSession() {
  const { ApiSessionProvider } = await import("./session");
  const provider = ApiSessionProvider({ children: null }) as ReactElement<{ value: ReturnType<typeof useApiSession> }>;
  return provider.props.value;
}

function findPress(node: ReactNode, label: string): (() => void) | undefined {
  if (!isValidElement<{ label?: string; onPress?: () => void; children?: ReactNode }>(node)) return;
  if (node.props.label === label) return node.props.onPress;
  for (const child of Children.toArray(node.props.children)) {
    const press = findPress(child, label);
    if (press) return press;
  }
}

function profileText(node: ReactNode): string[] {
  if (typeof node === "string") return [node];
  if (!isValidElement<{ children?: ReactNode; label?: string }>(node)) return [];
  return [...(node.props.label ? [node.props.label] : []), ...Children.toArray(node.props.children).flatMap(profileText)];
}

async function pressProfile(label: string) {
  const { default: Profile } = await import("../../app/(tabs)/profile");
  const press = findPress(Profile(), label);
  if (!press) throw new Error(`Missing profile action: ${label}`);
  press();
}

describe("native session deletion", () => {
  beforeEach(() => {
    vi.resetAllMocks();
    vi.stubGlobal("__DEV__", false);
    fixture.status = "signedIn";
    fixture.displayName = "Fortis User";
    fixture.contact = "";
    fixture.effects.length = 0;
    fixture.session = {
      kind: "oidc", baseUrl: "https://api.fortis.example", userId: "fortis-user",
      accessToken: "test-token", expiresAt: Date.now() + 1000, name: "", email: "",
    };
    fixture.deleteItemAsync.mockImplementation(async (key) => {
      if (key === oidcKey) throw deletionError;
    });
    fixture.deleteMyData.mockResolvedValue(undefined); // the backend erasure itself succeeds
  });

  afterEach(() => {
    vi.useRealTimers();
    vi.unstubAllGlobals();
  });

  it("gives a signed-out profile working login and account-creation actions instead of an empty identity", async () => {
    fixture.status = "signedOut";
    fixture.session = null;
    const { default: Profile } = await import("../../app/(tabs)/profile");
    const tree = Profile();
    expect(profileText(tree)).toContain("profile.notSignedIn");
    expect(profileText(tree)).not.toContain("Fortis User");
    expect(profileText(tree)).not.toContain("profile.dataSources");
    expect(profileText(tree)).not.toContain("profile.subsCount");
    const logIn = findPress(tree, "auth.logIn");
    const createAccount = findPress(tree, "auth.create");
    expect(logIn).toBeTypeOf("function");
    expect(createAccount).toBeTypeOf("function");
    logIn!();
    expect(fixture.router.push).toHaveBeenLastCalledWith("/sign-up?mode=login&from=profile");
    createAccount!();
    expect(fixture.router.push).toHaveBeenLastCalledWith("/sign-up?mode=signup&from=profile");
  });

  it("waits for stored credentials before offering guest actions", async () => {
    fixture.status = "loading";
    const { default: Profile } = await import("../../app/(tabs)/profile");
    const tree = Profile();
    expect(profileText(tree)).toContain("common.loading");
    expect(profileText(tree)).not.toContain("profile.notSignedIn");
    expect(findPress(tree, "auth.logIn")).toBeUndefined();
    expect(findPress(tree, "profile.delete")).toBeUndefined();
  });

  it("shows a retry when credential storage fails rather than claiming the account is signed out", async () => {
    fixture.status = "storageError";
    const { default: Profile } = await import("../../app/(tabs)/profile");
    const tree = Profile();
    expect(profileText(tree)).toContain("auth.storageErrorTitle");
    expect(profileText(tree)).not.toContain("profile.notSignedIn");
    expect(findPress(tree, "auth.logIn")).toBeUndefined();
    const retry = findPress(tree, "account.retry");
    expect(retry).toBeTypeOf("function");
    retry!();
    expect(fixture.retryStorage).toHaveBeenCalledOnce();
  });

  it("labels a signed-in OIDC account with missing display claims as a Fortis account", async () => {
    fixture.displayName = "";
    const { default: Profile } = await import("../../app/(tabs)/profile");
    const tree = Profile();
    expect(profileText(tree)).toContain("profile.accountName");
    expect(profileText(tree)).not.toContain("profile.devAccount");
    expect(findPress(tree, "auth.logIn")).toBeUndefined();
  });

  it("rejects sign-out and retains the active session when SecureStore deletion fails", async () => {
    const original = fixture.session;
    const session = await providerSession();

    await expect(session.signOut()).rejects.toBe(deletionError);
    expect(fixture.deleteItemAsync).toHaveBeenCalledWith(oidcKey);
    expect(fixture.session).toBe(original);
    expect(fixture.status).toBe("signedIn");
  });

  it("reports expiry cleanup failure without clearing the in-memory session", async () => {
    vi.useFakeTimers();
    const original = fixture.session;
    await providerSession();
    // The test starts with a signed-in session, so run its expiry effect rather than hydrating.
    const cleanup = fixture.effects.at(-1)?.();

    await vi.advanceTimersByTimeAsync(1000);
    expect(fixture.deleteItemAsync).toHaveBeenCalledWith(oidcKey);
    expect(fixture.session).toBe(original);
    expect(fixture.status).toBe("storageError");
    if (cleanup) cleanup();
  });

  it("clears the expired session when storage retry succeeds", async () => {
    vi.useFakeTimers();
    const expiredSession = JSON.stringify(fixture.session);
    fixture.getItemAsync.mockImplementation(async (key) => key === oidcKey ? expiredSession : null);
    const session = await providerSession();
    const cleanup = fixture.effects.at(-1)?.();

    await vi.advanceTimersByTimeAsync(1000);
    expect(fixture.status).toBe("storageError");

    fixture.deleteItemAsync.mockResolvedValue(undefined);
    session.retryStorage();
    expect(fixture.status).toBe("loading");
    await vi.advanceTimersByTimeAsync(0);

    expect(fixture.deleteItemAsync.mock.lastCall).toEqual([oidcKey]);
    expect(fixture.session).toBeNull();
    expect(fixture.status).toBe("signedOut");
    if (cleanup) cleanup();
  });

  it.each(["auth.signOut", "profile.delete"])("keeps the profile open when %s cannot clear credentials", async (label) => {
    const original = fixture.session;
    fixture.signOut.mockImplementation((await providerSession()).signOut);

    await pressProfile(label);
    if (label === "profile.delete") {
      fixture.alert.mock.lastCall?.[2]?.find((button) => button.onPress)?.onPress?.();
    }

    await vi.waitFor(() => expect(fixture.alert).toHaveBeenLastCalledWith("auth.storageErrorTitle", "auth.signOutError"));
    expect(fixture.session).toBe(original);
    expect(fixture.status).toBe("signedIn");
    expect(fixture.deleteAll).not.toHaveBeenCalled();
    expect(fixture.router.replace).not.toHaveBeenCalled();
    expect(fixture.router.push).not.toHaveBeenCalled();
  });

  it("waits for the saved session to be deleted before clearing local data or opening onboarding", async () => {
    const deletion = Promise.withResolvers<void>();
    fixture.deleteItemAsync.mockImplementation(async (key) => {
      if (key === oidcKey) await deletion.promise;
    });
    fixture.signOut.mockImplementation((await providerSession()).signOut);

    await pressProfile("profile.delete");
    fixture.alert.mock.lastCall?.[2]?.find((button) => button.onPress)?.onPress?.();

    await vi.waitFor(() => expect(fixture.deleteItemAsync).toHaveBeenCalledWith(oidcKey));
    expect(fixture.session).not.toBeNull();
    expect(fixture.deleteAll).not.toHaveBeenCalled();
    expect(fixture.router.replace).not.toHaveBeenCalled();

    // Signed in: the account is erased on the backend before the saved session is deleted.
    expect(fixture.deleteMyData).toHaveBeenCalledOnce();
    expect(fixture.deleteMyData).toHaveBeenCalledBefore(fixture.deleteItemAsync);

    deletion.resolve();
    await vi.waitFor(() => expect(fixture.router.replace).toHaveBeenCalledExactlyOnceWith("/onboarding"));
    expect(fixture.deleteAll).toHaveBeenCalledBefore(fixture.router.replace);
    expect(fixture.session).toBeNull();
    expect(fixture.status).toBe("signedOut");
  });
});
