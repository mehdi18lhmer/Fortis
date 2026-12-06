// Setup 2 · Create your account / Log in. `?mode=login` opens on the Log in tab.
// Fori waves, and covers its eyes while the password field is focused.
import { useLocalSearchParams, useRouter } from "expo-router";
import { useRef, useState } from "react";
import { Alert, LayoutAnimation, ScrollView, StyleSheet, TextInput, View } from "react-native";
import { LinearGradient } from "expo-linear-gradient";
import { ForiWaiting, RoundButton } from "../src/components/fori/experience";
import { useSafeAreaInsets } from "react-native-safe-area-context";
import { Fori } from "../src/components/fori/Fori";
import { Checkbox, Field, FormScreen, OrDivider, TextField } from "../src/components/forms";
import { SetupHeader } from "../src/components/setup";
import { Icon } from "../src/components/Icon";
import { haptic, Tap } from "../src/components/Tap";
import { T } from "../src/components/Text";
import { IconButton, PrimaryButton, SecondaryButton } from "../src/components/ui";
import { AFTER_SIGN_IN } from "../src/features/account/flow";
import { useGoogleSignIn } from "../src/features/account/google";
import { useAccount } from "../src/features/account/store";
import { logInErrors, signUpErrors, type SignUpField } from "../src/features/account/validate";
import { t } from "../src/i18n";
import { colors } from "../src/theme";

type Mode = "signup" | "login";

export default function SignUp() {
  const router = useRouter();
  const insets = useSafeAreaInsets();
  const params = useLocalSearchParams<{ mode?: string; from?: string }>();
  const { signUp, logIn } = useAccount();
  const googleSignIn = useGoogleSignIn();

  const [mode, setMode] = useState<Mode>(params.mode === "login" ? "login" : "signup");
  const [formVisible, setFormVisible] = useState(params.mode === "login");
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
      router.replace(AFTER_SIGN_IN);
    }
  };

  // Development builds only (see submit): the developer login continues like any log-in once it works.
  const devLogin = () => router.push("/dev/backend?then=connect");
  const continueWithoutAccount = () => router.replace("/home");

  const google = async () => {
    const result = await googleSignIn.start();
    if (result === "ok") {
      haptic("success");
      if (params.from === "gmail") {
        if (router.canGoBack()) router.back();
        else router.replace("/connect-gmail");
      } else {
        router.replace(AFTER_SIGN_IN);
      }
    } else if (result !== "cancelled") {
      haptic("error");
      const message = result === "unsupported" ? "auth.googleNativeOnly"
        : result === "unavailable" ? "auth.googleUnavailableBody" : "auth.googleErrorBody";
      Alert.alert(t("auth.googleErrorTitle"), t(message));
    }
  };
  const back = () => (router.canGoBack() ? router.back() : router.replace("/onboarding"));

  if (googleSignIn.busy) return <ForiWaiting />;
  if (!formVisible) return <LinearGradient colors={[colors.white, colors.primarySoft, colors.primaryPale]} style={{ flex: 1, paddingHorizontal: 26, paddingTop: insets.top + 16, paddingBottom: insets.bottom + 24 }}>
    <View style={{ flexDirection: "row", justifyContent: "space-between", alignItems: "center" }}><T size={20} weight="bold" color={colors.primary}>fortis</T><RoundButton icon="close" label={t("common.close")} onPress={back} /></View>
    <ScrollView style={{ flex: 1 }} contentContainerStyle={{ flexGrow: 1, alignItems: "center", justifyContent: "center", gap: 22, paddingVertical: 24 }}>
      <Fori pose="wave" size={190} accessibilityLabel={t("fori.a11y.wave")} />
      <T size={43} weight="bold" tracking={-0.04} align="center" accessibilityRole="header">{t("experience.authTitle")}</T>
      <T size={16} lh={1.6} color={colors.ink3} align="center">{t("experience.authBody")}</T>
    </ScrollView>
    <View style={{ gap: 14 }}>
      <PrimaryButton label={t("auth.google")} onPress={google} disabled={googleSignIn.preparing} />
      <SecondaryButton label={t("experience.authEmail")} onPress={() => setFormVisible(true)} />
      <Tap onPress={() => { switchMode("login"); setFormVisible(true); }} accessibilityRole="button" style={{ padding: 12 }}><T size={14} align="center" weight="medium" color={colors.primary}>{t("experience.authSignIn")}</T></Tap>
      <Tap onPress={() => router.push("/privacy")} accessibilityRole="link"><T size={12} align="center" color={colors.muted}>{t("experience.privacyLink")}</T></Tap>
    </View>
  </LinearGradient>;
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
          size={86}
          accessibilityLabel={passwordFocused ? t("auth.foriPeek") : t("auth.foriWave")}
        />

      </View>

      <View style={styles.head}>
        <T size={26} weight="bold" tracking={-0.02} accessibilityRole="header">
          {t("experience.authForm")}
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
            <Tap onPress={() => router.push("/privacy")} accessibilityRole="link"><T size={13} color={colors.primary}>{t("experience.privacyLink")}</T></Tap>
            {shown("terms") ? <T size={12} color={colors.danger}>{t("auth.errTerms")}</T> : null}
          </View>
        ) : null}
      </View>
    </FormScreen>
  );
}

const styles = StyleSheet.create({
  top: { flexDirection: "row" },
  foriRow: { alignItems: "center", marginTop: 20 },
  bubble: { marginTop: 2, maxWidth: 236 },
  head: { marginTop: 20, alignItems: "center" },
  tabs: { flexDirection: "row", gap: 8, marginTop: 14 },
  tab: { height: 36, paddingHorizontal: 14, borderRadius: 12, alignItems: "center", justifyContent: "center" },
  tabOn: { backgroundColor: colors.primary, boxShadow: "0px 4px 10px rgba(31, 111, 235, 0.25)" },
  tabOff: { backgroundColor: colors.white, borderWidth: 1, borderColor: colors.line },
  fields: { gap: 20, marginTop: 16 },
  eye: { width: 40, height: 40, alignItems: "center", justifyContent: "center" },
});
