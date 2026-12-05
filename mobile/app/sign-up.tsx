// Setup 2 · Create your account / Log in. `?mode=login` opens on the Log in tab.
// Fori waves, and covers its eyes while the password field is focused.
import { useLocalSearchParams, useRouter } from "expo-router";
import { useRef, useState } from "react";
import { Alert, LayoutAnimation, StyleSheet, TextInput, View } from "react-native";
import { Fori } from "../src/components/fori/Fori";
import { Checkbox, Field, FormScreen, OrDivider, TextField } from "../src/components/forms";
import { SetupHeader, SpeechBubble } from "../src/components/setup";
import { Icon } from "../src/components/Icon";
import { haptic, Tap } from "../src/components/Tap";
import { T } from "../src/components/Text";
import { IconButton, PrimaryButton, SecondaryButton } from "../src/components/ui";
import { AFTER_SIGN_IN } from "../src/features/account/flow";
import { useGoogleSignIn } from "../src/features/account/google";
import { useAccount } from "../src/features/account/store";
import { logInErrors, signUpErrors, type SignUpField } from "../src/features/account/validate";
import { useSubscriptions } from "../src/features/subscriptions/store";
import { t } from "../src/i18n";
import { colors } from "../src/theme";

type Mode = "signup" | "login";

export default function SignUp() {
  const router = useRouter();
  const params = useLocalSearchParams<{ mode?: string; from?: string }>();
  const { signUp, logIn } = useAccount();
  const googleSignIn = useGoogleSignIn();
  const { reset } = useSubscriptions();

  const [mode, setMode] = useState<Mode>(params.mode === "login" ? "login" : "signup");
  const [name, setName] = useState("");
  const [contact, setContact] = useState("");
  const [password, setPassword] = useState("");
  const [showPassword, setShowPassword] = useState(false);
  const [acceptedTerms, setAcceptedTerms] = useState(false);
  const [passwordFocused, setPasswordFocused] = useState(false);
  // Errors appear after the first submit, then update live as the person fixes them.
  const [submitted, setSubmitted] = useState(false);

  const nameRef = useRef<TextInput>(null);
  const contactRef = useRef<TextInput>(null);
  const passwordRef = useRef<TextInput>(null);

  const signup = mode === "signup";
  const errors: SignUpField[] = signup ? signUpErrors({ name, contact, password, acceptedTerms }) : logInErrors({ contact, password });
  const shown = (field: SignUpField) => submitted && errors.includes(field);

  const switchMode = (next: Mode) => {
    if (next === mode) return;
    LayoutAnimation.configureNext(LayoutAnimation.Presets.easeInEaseOut);
    setMode(next);
    setSubmitted(false);
  };

  const submit = async () => {
    setSubmitted(true);
    const first = errors[0];
    if (first) {
      haptic("error");
      ({ name: nameRef, contact: contactRef, password: passwordRef, terms: null })[first]?.current?.focus();
      return;
    }
    const result = signup ? await signUp({ name, contact, password }) : await logIn({ contact, password });
    if (result !== "ok") {
      haptic("error");
      if (__DEV__) {
        // Password login is unavailable. In development builds, offer the fixture login
        // or let the user continue with local data.
        Alert.alert(t("common.unavailableTitle"), `${t("auth.unavailableBody")}\n\n${t("auth.devHint")}`, [
          { text: t("auth.devLogin"), onPress: devLogin },
          { text: t("auth.devSkip"), onPress: continueWithoutAccount },
          { text: t("common.cancel"), style: "cancel" },
        ]);
        return;
      }
      Alert.alert(t("common.unavailableTitle"), t("auth.unavailableBody"));
      return;
    }
    haptic("success");
    if (signup) {
      router.push("/verify");
    } else {
      reset();
      router.replace(AFTER_SIGN_IN);
    }
  };

  // Development builds only (see submit): the developer login continues like any log-in once it works.
  const devLogin = () => router.push("/dev/backend?then=connect");
  const continueWithoutAccount = () => {
    reset();
    router.replace("/home");
  };

  const google = async () => {
    const result = await googleSignIn.start();
    if (result === "ok") {
      reset();
      haptic("success");
      if (params.from === "gmail") {
        if (router.canGoBack()) router.back();
        else router.replace("/connect-gmail");
      } else {
        router.replace(AFTER_SIGN_IN);
      }
    } else if (result !== "cancelled") {
      haptic("error");
      Alert.alert(t("auth.googleErrorTitle"), t(result === "unavailable"
        ? "auth.googleUnavailableBody" : "auth.googleErrorBody"));
    }
  };
  const back = () => (router.canGoBack() ? router.back() : router.replace("/onboarding"));

  return (
    <FormScreen
      footer={
        <>
          <PrimaryButton label={signup ? t("auth.create") : t("auth.logIn")} onPress={submit} haptics="none" />
          <OrDivider label={t("auth.or")} />
          <SecondaryButton label={t("auth.google")} onPress={google}
            disabled={googleSignIn.busy || googleSignIn.preparing} />
        </>
      }
    >
      {signup ? (
        <SetupHeader step={2} onBack={back} />
      ) : (
        <View style={styles.top}>
          <IconButton icon="arrowLeft" label={t("common.back")} onPress={back} />
        </View>
      )}

      <View style={styles.foriRow}>
        <Fori
          pose={passwordFocused ? "peek" : "wave"}
          size={64}
          accessibilityLabel={passwordFocused ? t("auth.foriPeek") : t("auth.foriWave")}
        />
        <SpeechBubble style={styles.bubble}>{t("auth.bubble")}</SpeechBubble>
      </View>

      <View style={styles.head}>
        <T size={26} weight="bold" tracking={-0.02} accessibilityRole="header">
          {signup ? t("auth.createTitle") : t("auth.loginTitle")}
        </T>
        <T size={14} lh={1.5} color={colors.ink3} style={{ marginTop: 6 }}>
          {signup ? t("auth.createBody") : t("auth.loginBody")}
        </T>
      </View>

      <View style={styles.tabs} accessibilityRole="tablist">
        {(["signup", "login"] as const).map((key) => {
          const on = key === mode;
          return (
            <Tap
              key={key}
              onPress={() => switchMode(key)}
              haptics="selection"
              pressScale={0.95}
              style={[styles.tab, on ? styles.tabOn : styles.tabOff]}
              accessibilityRole="tab"
              accessibilityState={{ selected: on }}
              accessibilityLabel={key === "signup" ? t("auth.tabSignUp") : t("auth.tabLogIn")}
            >
              <T size={14} weight={on ? "semibold" : "medium"} color={on ? colors.white : colors.ink}>
                {key === "signup" ? t("auth.tabSignUp") : t("auth.tabLogIn")}
              </T>
            </Tap>
          );
        })}
      </View>

      <View style={styles.fields}>
        {signup ? (
          <Field label={t("auth.name")} error={shown("name") ? t("auth.errName") : undefined}>
            <TextField
              ref={nameRef}
              value={name}
              onChangeText={setName}
              placeholder={t("auth.namePlaceholder")}
              accessibilityLabel={t("auth.name")}
              invalid={shown("name")}
              autoComplete="name"
              textContentType="name"
              autoCapitalize="words"
              returnKeyType="next"
              submitBehavior="submit"
              onSubmitEditing={() => contactRef.current?.focus()}
            />
          </Field>
        ) : null}

        <Field label={t("auth.contact")} error={shown("contact") ? t("auth.errContact") : undefined}>
          <TextField
            ref={contactRef}
            value={contact}
            onChangeText={setContact}
            placeholder={t("auth.contactPlaceholder")}
            accessibilityLabel={t("auth.contact")}
            invalid={shown("contact")}
            keyboardType="email-address"
            autoCapitalize="none"
            autoCorrect={false}
            autoComplete="email"
            textContentType="username"
            returnKeyType="next"
            submitBehavior="submit"
            onSubmitEditing={() => passwordRef.current?.focus()}
          />
        </Field>

        <Field
          label={t("auth.password")}
          error={shown("password") ? (signup ? t("auth.errPassword") : t("auth.errPasswordLogin")) : undefined}
        >
          <TextField
            ref={passwordRef}
            value={password}
            onChangeText={setPassword}
            placeholder={signup ? t("auth.passwordPlaceholder") : t("auth.passwordLoginPlaceholder")}
            accessibilityLabel={t("auth.password")}
            invalid={shown("password")}
            secureTextEntry={!showPassword}
            onFocus={() => setPasswordFocused(true)}
            onBlur={() => setPasswordFocused(false)}
            autoCapitalize="none"
            autoCorrect={false}
            autoComplete={signup ? "new-password" : "current-password"}
            textContentType={signup ? "newPassword" : "password"}
            returnKeyType="done"
            onSubmitEditing={submit}
            accessory={
              <Tap
                onPress={() => setShowPassword((v) => !v)}
                haptics="selection"
                pressScale={0.9}
                style={styles.eye}
                accessibilityLabel={showPassword ? t("auth.hidePassword") : t("auth.showPassword")}
              >
                <Icon name={showPassword ? "eyeOff" : "eye"} size={20} color={colors.muted} />
              </Tap>
            }
          />
        </Field>

        {signup ? (
          <View style={{ gap: 4 }}>
            <Checkbox checked={acceptedTerms} onChange={setAcceptedTerms} label={t("auth.terms")} invalid={shown("terms")} />
            {shown("terms") ? <T size={12} color={colors.danger}>{t("auth.errTerms")}</T> : null}
          </View>
        ) : null}
      </View>
    </FormScreen>
  );
}

const styles = StyleSheet.create({
  top: { flexDirection: "row" },
  foriRow: { flexDirection: "row", alignItems: "flex-start", gap: 12, marginTop: 14 },
  bubble: { marginTop: 2, maxWidth: 236 },
  head: { marginTop: 12 },
  tabs: { flexDirection: "row", gap: 8, marginTop: 14 },
  tab: { height: 36, paddingHorizontal: 14, borderRadius: 12, alignItems: "center", justifyContent: "center" },
  tabOn: { backgroundColor: colors.primary, boxShadow: "0px 4px 10px rgba(31, 111, 235, 0.25)" },
  tabOff: { backgroundColor: colors.white, borderWidth: 1, borderColor: colors.line },
  fields: { gap: 20, marginTop: 16 },
  eye: { width: 40, height: 40, alignItems: "center", justifyContent: "center" },
});
