import { useLocalSearchParams, useRouter } from "expo-router";
import { useRef, useState } from "react";
import { Alert, LayoutAnimation, ScrollView, StyleSheet, TextInput, View } from "react-native";
import { LinearGradient } from "expo-linear-gradient";
import { useSafeAreaInsets } from "react-native-safe-area-context";
import { ForiWaiting, RoundButton } from "../src/components/fori/experience";
import { Fori } from "../src/components/fori/Fori";
import { Checkbox, Field, FormScreen, OrDivider, TextField } from "../src/components/forms";
import { SetupHeader } from "../src/components/setup";
import { haptic, Tap } from "../src/components/Tap";
import { T } from "../src/components/Text";
import { IconButton, PrimaryButton, SecondaryButton } from "../src/components/ui";
import { AFTER_SIGN_IN } from "../src/features/account/flow";
import { useEmailPasswordSignIn } from "../src/features/account/emailPassword";
import { useGoogleSignIn } from "../src/features/account/google";
import { emailAuthErrors } from "../src/features/account/validate";
import { t } from "../src/i18n";
import { colors } from "../src/theme";

type Mode = "signup" | "login";

export default function SignUp() {
  const router = useRouter();
  const insets = useSafeAreaInsets();
  const params = useLocalSearchParams<{ mode?: string; from?: string }>();
  const [mode, setMode] = useState<Mode>(params.mode === "login" ? "login" : "signup");
  const [formVisible, setFormVisible] = useState(params.mode === "login");
  const [email, setEmail] = useState("");
  const [acceptedTerms, setAcceptedTerms] = useState(false);
  const [submitted, setSubmitted] = useState(false);
  const emailRef = useRef<TextInput>(null);

  const signup = mode === "signup";
  const emailAuth = useEmailPasswordSignIn(mode, email);
  const googleSignIn = useGoogleSignIn();
  const errors = emailAuthErrors({ email, mode, acceptedTerms });
  const shown = (field: "email" | "terms") => submitted && errors.includes(field);

  const switchMode = (next: Mode) => {
    if (next === mode) return;
    LayoutAnimation.configureNext(LayoutAnimation.Presets.easeInEaseOut);
    setMode(next);
    setSubmitted(false);
    setFormVisible(true);
  };

  const submitEmail = async () => {
    setSubmitted(true);
    const first = errors[0];
    if (first) {
      haptic("error");
      if (first === "email") emailRef.current?.focus();
      return;
    }

    const result = await emailAuth.start();
    if (result === "ok") {
      haptic("success");
      router.replace(signup ? "/interests" : AFTER_SIGN_IN);
      return;
    }
    if (result === "cancelled") return;
    haptic("error");
    if (result === "verification-required") {
      Alert.alert(t("auth.emailVerificationTitle"), t("auth.emailVerificationBody"), [
        { text: t("auth.switchToLogin"), onPress: () => switchMode("login") },
        { text: t("common.cancel"), style: "cancel" },
      ]);
      return;
    }
    const message = result === "unsupported" ? t("auth.emailNativeOnly")
      : result === "unavailable" ? t("auth.emailUnavailable")
        : t("auth.emailErrorBody");
    Alert.alert(t("auth.emailErrorTitle"), message);
  };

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

  if (googleSignIn.busy || emailAuth.busy) return <ForiWaiting />;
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
      <Tap onPress={() => switchMode("login")} accessibilityRole="button" style={{ padding: 12 }}><T size={14} align="center" weight="medium" color={colors.primary}>{t("experience.authSignIn")}</T></Tap>
      <Tap onPress={() => router.push("/privacy")} accessibilityRole="link"><T size={12} align="center" color={colors.muted}>{t("experience.privacyLink")}</T></Tap>
    </View>
  </LinearGradient>;

  return (
    <FormScreen
      footer={
        <>
          <PrimaryButton label={signup ? t("auth.create") : t("auth.logIn")} onPress={submitEmail} disabled={emailAuth.preparing} haptics="none" />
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
        <Fori pose="wave" size={86} accessibilityLabel={t("auth.foriWave")} />
      </View>

      <View style={styles.head}>
        <T size={26} weight="bold" tracking={-0.02} accessibilityRole="header">
          {t("experience.authForm")}
        </T>
        <T size={14} lh={1.5} color={colors.ink3} style={{ marginTop: 6 }}>
          {signup ? t("auth.createBody") : t("auth.loginBody")}
        </T>
        <T size={12} lh={1.5} color={colors.muted} align="center" style={{ marginTop: 8 }}>
          {t("auth.hostedAuthHint")}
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
        <Field label={t("auth.email")} error={shown("email") ? t("auth.errEmail") : undefined}>
          <TextField
            ref={emailRef}
            value={email}
            onChangeText={setEmail}
            placeholder={t("auth.emailPlaceholder")}
            accessibilityLabel={t("auth.email")}
            invalid={shown("email")}
            keyboardType="email-address"
            autoCapitalize="none"
            autoCorrect={false}
            autoComplete="email"
            textContentType="emailAddress"
            returnKeyType="done"
            onSubmitEditing={submitEmail}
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
  head: { marginTop: 20, alignItems: "center" },
  tabs: { flexDirection: "row", gap: 8, marginTop: 14 },
  tab: { height: 36, paddingHorizontal: 14, borderRadius: 12, alignItems: "center", justifyContent: "center" },
  tabOn: { backgroundColor: colors.primary, boxShadow: "0px 4px 10px rgba(31, 111, 235, 0.25)" },
  tabOff: { backgroundColor: colors.white, borderWidth: 1, borderColor: colors.line },
  fields: { gap: 20, marginTop: 16 },
});
