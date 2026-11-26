// Check your email (design screen 13): six code boxes, a resend countdown, and Verify.
// One hidden TextInput holds the code so paste, iOS "From Messages" autofill and backspace all work;
// the six boxes only draw it.
import { Redirect, useRouter } from "expo-router";
import { useEffect, useRef, useState } from "react";
import { LayoutAnimation, StyleSheet, TextInput, View } from "react-native";
import { Fori } from "../src/components/fori/Fori";
import { FormScreen } from "../src/components/forms";
import { SetupHeader } from "../src/components/setup";
import { Icon } from "../src/components/Icon";
import { haptic } from "../src/components/Tap";
import { T } from "../src/components/Text";
import { LinkButton, PrimaryButton } from "../src/components/ui";
import { RESEND_SECONDS, useAccount } from "../src/features/account/store";
import { formatCountdown, isCompleteCode } from "../src/features/account/validate";
import { useSubscriptions } from "../src/features/subscriptions/store";
import { t } from "../src/i18n";
import { colors, fonts } from "../src/theme";

const LENGTH = 6;

export default function Verify() {
  const router = useRouter();
  const { account, pendingCode, codeSentAt, verify, resendCode } = useAccount();
  const { reset } = useSubscriptions();
  const [code, setCode] = useState("");
  const [focused, setFocused] = useState(true);
  const [wrong, setWrong] = useState(false);
  const [resent, setResent] = useState(false);
  // Bumped on every wrong code or resend: remounts the hidden input so the native text box starts empty.
  // (Only resetting React state left the old 6 digits in the native field, and maxLength then blocked typing.)
  const [attempt, setAttempt] = useState(0);
  const [now, setNow] = useState(() => Date.now());
  const input = useRef<TextInput>(null);

  // Fori cheers for a second when the sixth digit goes in.
  const [cheering, setCheering] = useState(false);
  const cheerTimer = useRef<ReturnType<typeof setTimeout>>(undefined);
  useEffect(() => () => clearTimeout(cheerTimer.current), []);

  // Tick once a second for the resend countdown.
  useEffect(() => {
    const timer = setInterval(() => setNow(Date.now()), 1000);
    return () => clearInterval(timer);
  }, []);

  if (!account) return <Redirect href="/sign-up" />;

  const phone = account.contactKind === "phone";
  const remaining = codeSentAt ? RESEND_SECONDS - (now - codeSentAt) / 1000 : 0;
  const complete = isCompleteCode(code);

  const onChange = (text: string) => {
    const next = text.replace(/\D/g, "").slice(0, LENGTH);
    if (isCompleteCode(next) && !isCompleteCode(code)) {
      haptic("success");
      setCheering(true);
      clearTimeout(cheerTimer.current);
      cheerTimer.current = setTimeout(() => setCheering(false), 1000);
    }
    setCode(next);
    if (wrong) setWrong(false);
  };

  const submit = () => {
    if (!complete) return;
    if (verify(code)) {
      haptic("success");
      // Demo build: new accounts also open on the sample (demo) subscriptions so Home shows the full dashboard.
      reset("sample");
      router.replace("/interests");
    } else {
      haptic("error");
      LayoutAnimation.configureNext(LayoutAnimation.Presets.easeInEaseOut);
      setWrong(true);
      setCode("");
      setAttempt((n) => n + 1);
    }
  };

  const resend = () => {
    resendCode();
    setCode("");
    setAttempt((n) => n + 1);
    setWrong(false);
    setResent(true);
    setNow(Date.now());
    setTimeout(() => setResent(false), 2500);
  };

  // The box the next digit goes into (the last one once all six are typed).
  const active = Math.min(code.length, LENGTH - 1);

  return (
    <FormScreen footer={<PrimaryButton label={t("verify.verify")} onPress={submit} disabled={!complete} />}>
      <SetupHeader step={3} onBack={() => router.back()} />

      <View style={styles.center}>
        <Fori pose={cheering ? "cheer" : "mail"} size={104} accessibilityLabel={cheering ? t("verify.foriCheer") : t("verify.foriMail")} />
        <T size={26} weight="bold" tracking={-0.02} align="center" style={{ marginTop: 22 }} accessibilityRole="header">
          {phone ? t("verify.titlePhone") : t("verify.titleEmail")}
        </T>
        <T size={14} lh={1.5} color={colors.ink3} align="center" style={styles.body}>
          {t("verify.body", { contact: account.contact })}
        </T>

        <View style={styles.boxes}>
          {Array.from({ length: LENGTH }, (_, i) => {
            const digit = code[i];
            const isActive = focused && i === active && !(complete && i === LENGTH - 1 && digit);
            return (
              <View key={i} style={[styles.box, isActive && styles.boxActive, wrong && styles.boxWrong]}>
                <T size={22} weight="bold">{digit ?? ""}</T>
              </View>
            );
          })}
          {/* A real, full-size field laid over the boxes with invisible text: taps anywhere on the boxes
              focus it, and paste / "From Messages" autofill / backspace all work natively. */}
          <TextInput
            key={attempt}
            ref={input}
            value={code}
            onChangeText={onChange}
            onFocus={() => setFocused(true)}
            onBlur={() => setFocused(false)}
            onSubmitEditing={submit}
            keyboardType="number-pad"
            textContentType="oneTimeCode"
            autoComplete="one-time-code"
            maxLength={LENGTH}
            autoFocus
            caretHidden
            contextMenuHidden={false}
            selectionColor="transparent"
            style={styles.codeInput}
            accessibilityLabel={t("verify.codeA11y", { count: code.length })}
            accessibilityHint={wrong ? t("verify.wrong") : undefined}
          />
        </View>

        {wrong ? (
          <T size={13} color={colors.danger} align="center" style={{ marginTop: 12 }} accessibilityLiveRegion="assertive">
            {t("verify.wrong")}
          </T>
        ) : null}

        <View style={styles.resend}>
          {remaining > 0 ? (
            <T size={13} color={colors.muted}>
              {t("verify.resendIn")} <T size={13} weight="bold">{formatCountdown(remaining)}</T>
            </T>
          ) : (
            <LinkButton label={t("verify.resend")} onPress={resend} />
          )}
          {resent ? <T size={12} color={colors.primary}>{t("verify.resent")}</T> : null}
        </View>

        {pendingCode ? (
          <View style={styles.demo}>
            <Icon name="info" size={14} color={colors.primaryPressed} />
            <T size={12} lh={1.4} color={colors.primaryPressed} style={{ flexShrink: 1 }}>{t("verify.demo", { code: pendingCode })}</T>
          </View>
        ) : null}

        <View style={{ marginTop: 10 }}>
          <LinkButton label={phone ? t("verify.differentPhone") : t("verify.differentEmail")} onPress={() => router.back()} />
        </View>
      </View>
    </FormScreen>
  );
}

const styles = StyleSheet.create({
  center: { alignItems: "center", marginTop: 26 },
  body: { marginTop: 8, paddingHorizontal: 12 },
  boxes: { flexDirection: "row", gap: 10, marginTop: 22 },
  box: {
    width: 46,
    height: 56,
    borderRadius: 14,
    backgroundColor: colors.white,
    borderWidth: 1,
    borderColor: colors.line,
    alignItems: "center",
    justifyContent: "center",
    boxShadow: "0px 2px 6px rgba(17, 24, 39, 0.04)",
  },
  boxActive: { borderWidth: 2, borderColor: colors.primary },
  boxWrong: { borderColor: colors.danger },
  codeInput: { position: "absolute", left: 0, right: 0, top: 0, bottom: 0, color: "transparent", fontFamily: fonts.regular, fontSize: 1, textAlign: "center" },
  resend: { marginTop: 20, alignItems: "center", gap: 4, minHeight: 24 },
  demo: {
    flexDirection: "row",
    alignItems: "center",
    gap: 6,
    marginTop: 14,
    paddingHorizontal: 12,
    paddingVertical: 8,
    borderRadius: 12,
    backgroundColor: colors.primarySoft,
  },
});
