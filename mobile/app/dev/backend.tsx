// Developer sign-in to a local Fortis backend (development builds only; ARCHITECTURE.md §18 step 2 fixture).
//
// This screen tests the development fixture credentials against the API before
// saving them, then stores them in SecureStore (api/session.tsx). Open it from the Subscriptions tab, or
// with exp://<host>/--/dev/backend.
import { Redirect, useLocalSearchParams, useRouter } from "expo-router";
import { useState } from "react";
import { View } from "react-native";
import { ApiError, apiGet, type ApiSession } from "../../src/api/client";
import { DEFAULT_BASE_URL, useApiSession } from "../../src/api/session";
import { Field, FormScreen, TextField } from "../../src/components/forms";
import { T } from "../../src/components/Text";
import { IconButton, PrimaryButton, ScreenHeader, SecondaryButton } from "../../src/components/ui";
import { AFTER_SIGN_IN } from "../../src/features/account/flow";
import { t, useLanguage } from "../../src/i18n";
import { colors } from "../../src/theme";

/** The fixed dev user id from backend/core DevUserConfig. */
const DEV_USER_ID = "00000000-0000-4000-8000-00000000d0e5";

export default function DevBackend() {
  useLanguage();
  const router = useRouter();
  // ?then=connect when opened from the log-in screen: continue like any log-in (connect sources, then Home).
  // ?then=home goes straight to Home.
  const { then } = useLocalSearchParams<{ then?: string }>();
  const { session, signIn, signOut } = useApiSession();
  const [baseUrl, setBaseUrl] = useState(session?.baseUrl ?? DEFAULT_BASE_URL);
  const [userId, setUserId] = useState(session?.userId ?? DEV_USER_ID);
  const [password, setPassword] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | undefined>();

  if (!__DEV__) return <Redirect href="/(tabs)/subscriptions" />;

  const back = () => (router.canGoBack() ? router.back() : router.replace("/(tabs)/subscriptions"));

  const save = async () => {
    if (busy) return;
    if (!baseUrl.trim() || !userId.trim() || !password) {
      setError(t("account.dev.missing"));
      return;
    }
    const candidate: ApiSession = { baseUrl, userId: userId.trim(), password };
    setBusy(true);
    setError(undefined);
    try {
      await apiGet(candidate, "/v1/subscriptions"); // only saved if the backend accepts it
      await signIn(candidate);
      if (then === "connect") router.replace(AFTER_SIGN_IN);
      else if (then === "home") router.replace("/home");
      else back();
    } catch (e) {
      // Keep what was typed so the developer can fix it and retry.
      if (e instanceof ApiError && e.kind === "UNAUTHORIZED") setError(t("account.dev.errorUnauthorized"));
      else if (e instanceof ApiError && e.kind === "OFFLINE") setError(t("account.dev.errorOffline", { url: baseUrl.trim() }));
      else setError(t("account.dev.errorServer", { status: e instanceof ApiError ? e.status : 0 }));
    } finally {
      setBusy(false);
    }
  };

  const disconnect = async () => {
    if (busy) return;
    setBusy(true);
    setError(undefined);
    try {
      await signOut();
      setPassword("");
    } catch {
      setError(t("auth.signOutError"));
    } finally {
      setBusy(false);
    }
  };

  return (
    <FormScreen
      footer={
        <View style={{ gap: 10 }}>
          <PrimaryButton label={busy ? t("account.dev.testing") : t("account.dev.save")} onPress={save} disabled={busy} />
          {session ? <SecondaryButton label={t("account.dev.signOut")} onPress={disconnect} disabled={busy} /> : null}
        </View>
      }
    >
      <ScreenHeader title={t("account.dev.title")} left={<IconButton icon="arrowLeft" label={t("common.back")} onPress={back} />} />
      <T size={13} color={colors.ink2}>{t("account.dev.intro")}</T>
      {session ? <T size={13} weight="semibold" color={colors.primary}>{t("account.dev.signedInAs", { user: session.userId })}</T> : null}

      <Field label={t("account.dev.url")}>
        <TextField value={baseUrl} onChangeText={setBaseUrl} autoCapitalize="none" autoCorrect={false} keyboardType="url" textContentType="URL" />
      </Field>
      <T size={12} color={colors.muted}>{t("account.dev.hint")}</T>
      <Field label={t("account.dev.userId")}>
        <TextField value={userId} onChangeText={setUserId} autoCapitalize="none" autoCorrect={false} textContentType="username" />
      </Field>
      <Field label={t("account.dev.password")} error={error}>
        <TextField
          value={password}
          onChangeText={setPassword}
          secureTextEntry
          autoCapitalize="none"
          autoCorrect={false}
          textContentType="password"
          autoFocus={!session} // the address and user id are prefilled: the password is what is left
          invalid={Boolean(error)}
          onSubmitEditing={save}
        />
      </Field>
    </FormScreen>
  );
}
