// Add receipt (design screen 8). Fortis reads the receipt and proposes the
// details; nothing is saved until the customer confirms (ARCHITECTURE.md §0 rule 6, §3.1).
import * as Clipboard from "expo-clipboard";
import * as DocumentPicker from "expo-document-picker";
import { useLocalSearchParams, useRouter } from "expo-router";
import { useEffect, useMemo, useState, type ReactNode } from "react";
import { Alert, Keyboard, ScrollView, StyleSheet, TextInput, View } from "react-native";
import { useSafeAreaInsets } from "react-native-safe-area-context";
import type { BillingCycle } from "@fortis/contracts";
import { useApiSession } from "../src/api/session";
import { Icon } from "../src/components/Icon";
import { haptic, Tap } from "../src/components/Tap";
import { T } from "../src/components/Text";
import { BOTTOM_BAR_SPACE, BottomBar, Card, FilterChips, IconButton, PrimaryButton, ScreenHeader, SecondaryButton, SkyBackground, SmallButton, Tag, TopScrim } from "../src/components/ui";
import { useAccount, useDisplayUser } from "../src/features/account/store";
import { errorMessage } from "../src/features/account-subscriptions/AccountSection";
import { grantConsent, sendReceipt } from "../src/features/account-subscriptions/api";
import { consentNeed } from "../src/features/account-subscriptions/consent";
import { newIdempotencyKey } from "../src/features/account-subscriptions/review";
import { isComplete, parseReceipt, type ReceiptDraft } from "../src/features/subscriptions/receipt";
import { useSubscriptions } from "../src/features/subscriptions/store";
import { t, useTextDirection } from "../src/i18n";
import { cycleLabel, formatFullDate, formatMoney } from "../src/lib/format";
import { colors, fonts, PAGE_X, radius } from "../src/theme";

type Tab = "paste" | "upload" | "forward";

/** Edits the customer typed over what Fortis found. Kept as text until saved. */
interface Overrides {
  merchant?: string;
  plan?: string;
  amount?: string;
  cycle?: BillingCycle;
  date?: string;
}

function applyOverrides(found: ReceiptDraft, edits: Overrides): ReceiptDraft {
  const amount = edits.amount !== undefined ? Number(edits.amount.replace(",", ".")) : undefined;
  const validDate = edits.date !== undefined && /^\d{4}-\d{2}-\d{2}$/.test(edits.date) && !Number.isNaN(new Date(edits.date).getTime());
  return {
    merchant: edits.merchant !== undefined ? edits.merchant.trim() || undefined : found.merchant,
    plan: edits.plan !== undefined ? edits.plan.trim() || undefined : found.plan,
    price:
      amount !== undefined
        ? Number.isFinite(amount) && amount > 0
          ? { amount: Math.round(amount * 100), currency: found.price?.currency ?? "MAD" }
          : undefined
        : found.price,
    cycle: edits.cycle ?? found.cycle,
    nextRenewalAt: edits.date !== undefined ? (validDate ? edits.date : undefined) : found.nextRenewalAt,
  };
}

function FoundRow({ label, value, editing, input, last, onPress }: {
  label: string;
  value: string | undefined;
  editing: boolean;
  input?: ReactNode;
  last?: boolean;
  onPress?: () => void;
}) {
  const a11y = `${label}: ${value ?? t("receipt.missing")}`;
  const content = (
    <>
      <T size={14} weight="semibold" color={value ? (onPress ? colors.primary : colors.ink) : colors.muted}>{value ?? t("receipt.missing")}</T>
      {value ? <Icon name="check" size={16} color={colors.primary} strokeWidth={2.6} /> : <Icon name="info" size={16} color={colors.warning} />}
    </>
  );
  return (
    <View style={[styles.foundRow, !last && styles.foundDivider]}>
      <T size={13} color={colors.muted}>{label}</T>
      {editing && input ? (
        input
      ) : onPress ? (
        <Tap onPress={onPress} haptics="selection" style={styles.foundValue} accessibilityLabel={a11y} accessibilityHint={t("receipt.toggleHint")}>
          {content}
        </Tap>
      ) : (
        <View style={styles.foundValue} accessible accessibilityLabel={a11y}>
          {content}
        </View>
      )}
    </View>
  );
}

function FieldInput({ value, onChangeText, placeholder, keyboardType }: { value: string; onChangeText: (v: string) => void; placeholder: string; keyboardType?: "decimal-pad" | "default" }) {
  const textDirection = useTextDirection();
  return (
    <TextInput
      value={value}
      onChangeText={onChangeText}
      placeholder={placeholder}
      placeholderTextColor={colors.muted}
      keyboardType={keyboardType}
      autoCorrect={false}
      selectTextOnFocus
      returnKeyType="done"
      style={[styles.fieldInput, keyboardType === "decimal-pad" ? { textAlign: "left", writingDirection: "ltr" } : textDirection]}
      accessibilityLabel={placeholder}
    />
  );
}

export default function AddReceipt() {
  const textDirection = useTextDirection();
  const router = useRouter();
  const { forwardingAddress } = useDisplayUser();
  const { forwardingAvailable, forwardingEnabled } = useAccount();
  const insets = useSafeAreaInsets();
  const params = useLocalSearchParams<{ tab?: Tab }>();
  const { state, saveReceipt } = useSubscriptions();
  const [tab, setTab] = useState<Tab>(params.tab === "upload" || params.tab === "forward" ? params.tab : "paste");
  const [text, setText] = useState("");
  const [editing, setEditing] = useState(false);
  const [edits, setEdits] = useState<Overrides>({});
  const [file, setFile] = useState<DocumentPicker.DocumentPickerAsset | null>(null);
  const [copied, setCopied] = useState(false);
  const [keyboardOpen, setKeyboardOpen] = useState(false);
  // Connected to the Fortis backend: the receipt is read by the Discovery Agent there, not on the phone.
  const { status: sessionStatus, session } = useApiSession();
  const backend = sessionStatus === "signedIn";
  const [sending, setSending] = useState(false);
  const [sendError, setSendError] = useState<string | undefined>();
  // One key per receipt text: a retry after a network error re-sends the SAME key, so the backend
  // returns the receipt it already has instead of saving it twice (ARCHITECTURE.md §19).
  const [idempotencyKey, setIdempotencyKey] = useState<string | null>(null);

  useEffect(() => {
    const show = Keyboard.addListener("keyboardDidShow", () => setKeyboardOpen(true));
    const hide = Keyboard.addListener("keyboardDidHide", () => setKeyboardOpen(false));
    return () => {
      show.remove();
      hide.remove();
    };
  }, []);

  const found = useMemo(() => parseReceipt(text), [text]);
  const draft = useMemo(() => applyOverrides(found, edits), [edits, found]);
  const complete = isComplete(draft);
  const close = () => (router.canGoBack() ? router.back() : router.replace("/home"));

  const startEditing = () => {
    haptic("selection");
    if (!editing) {
      setEdits({
        merchant: draft.merchant ?? "",
        plan: draft.plan ?? "",
        amount: draft.price ? String(draft.price.amount / 100) : "",
        cycle: draft.cycle,
        date: draft.nextRenewalAt ?? "",
      });
    }
    setEditing((v) => !v);
  };

  const save = () => {
    if (!isComplete(draft)) return;
    haptic("success");
    const id = saveReceipt(draft, text.trim());
    router.dismiss();
    router.push(`/subscription/${id}`);
  };

  /**
   * Sends the text to the backend; on success, waits there for the Discovery Agent's proposal.
   * `allow` = the consent the user just accepted in the dialog below: granted first, then the receipt is sent.
   */
  const deliver = async (key: string, allow?: Parameters<typeof grantConsent>[1]) => {
    setSending(true);
    setSendError(undefined);
    try {
      if (allow) await grantConsent(session, allow);
      const receipt = await sendReceipt(session, { idempotencyKey: key, text: text.trim() });
      haptic("success");
      router.replace(`/receipt-status/${receipt.receiptId}`);
    } catch (error) {
      // No consent yet (403, ARCHITECTURE.md §19.1): nothing was saved. Ask, and send again only if allowed.
      const need = allow ? null : consentNeed(error);
      if (need?.kind === "ask") {
        Alert.alert(t("receipt.consentTitle"), t("receipt.consentBody"), [
          { text: t("common.notNow"), style: "cancel", onPress: () => setSendError(t("receipt.consentDeclined")) },
          { text: t("receipt.consentAllow"), onPress: () => void deliver(key, need.request) },
        ]);
      } else if (need?.kind === "appOutdated") {
        setSendError(t("receipt.consentAppOutdated"));
      } else {
        setSendError(errorMessage(error)); // keep the text so the user can retry
      }
    } finally {
      setSending(false);
    }
  };

  const send = () => {
    if (sending || !text.trim()) return;
    const key = idempotencyKey ?? newIdempotencyKey();
    setIdempotencyKey(key);
    void deliver(key);
  };

  const pickFile = async () => {
    try {
      const result = await DocumentPicker.getDocumentAsync({ type: ["application/pdf", "image/*"], copyToCacheDirectory: false, multiple: false });
      if (!result.canceled) setFile(result.assets[0] ?? null);
    } catch {
      setFile(null);
    }
  };

  const copyAddress = async () => {
    if (!forwardingAddress) {
      Alert.alert(t("common.unavailableTitle"), t("receipt.forwardUnavailable"));
      return;
    }
    try {
      await Clipboard.setStringAsync(forwardingAddress);
    } catch {
      Alert.alert(t("common.unavailableTitle"), t("receipt.copyFailed"));
      return;
    }
    haptic("success");
    setCopied(true);
  };

  const existing = draft.merchant ? state.subscriptions.find((s) => s.merchant.toLowerCase() === draft.merchant!.toLowerCase()) : undefined;

  return (
    <View style={styles.screen}>
      <SkyBackground />
      <ScrollView
        keyboardShouldPersistTaps="handled"
        automaticallyAdjustKeyboardInsets
        contentContainerStyle={[styles.content, { paddingTop: insets.top + 12, paddingBottom: BOTTOM_BAR_SPACE + insets.bottom }]}
      >
        <ScreenHeader title={t("receipt.title")} left={<IconButton icon="close" label={t("common.close")} onPress={close} />} />

        <FilterChips<Tab>
          value={tab}
          onChange={setTab}
          options={[
            { key: "paste", label: t("receipt.tabPaste") },
            { key: "upload", label: t("receipt.tabUpload") },
            { key: "forward", label: t("receipt.tabForward") },
          ]}
        />

        {tab === "paste" ? (
          <>
            <Card style={{ gap: 8 }}>
              <T size={14} weight="semibold" nativeID="receipt-label">{t("receipt.textLabel")}</T>
              <TextInput
                value={text}
                onChangeText={(value) => {
                  setText(value);
                  setEdits({});
                  setEditing(false);
                  setIdempotencyKey(null); // a different text is a different receipt
                  setSendError(undefined);
                }}
                multiline
                textAlignVertical="top"
                placeholder={t("receipt.placeholder")}
                placeholderTextColor={colors.muted}
                accessibilityLabelledBy="receipt-label"
                accessibilityLabel={t("receipt.textLabel")}
                style={[styles.textarea, textDirection]}
              />
            </Card>

            {backend ? (
              <Card style={{ gap: 8 }}>
                <View style={styles.note}>
                  <Icon name="sparkle" size={16} color={colors.primary} />
                  <T size={13} lh={1.45} color={colors.ink3} style={{ flex: 1 }}>{t("account.send.note")}</T>
                </View>
                {sendError ? <T size={13} color={colors.danger} accessibilityLiveRegion="polite">{sendError}</T> : null}
              </Card>
            ) : (
              <Card style={{ gap: 6 }}>
                <View style={styles.foundHead}>
                  <T size={16} weight="semibold">{t("receipt.found")}</T>
                  <Tag icon="sparkle" label={t("receipt.ai")} />
                </View>
                {text.trim() ? (
                  <View>
                    <FoundRow
                      label={t("receipt.merchant")}
                      value={draft.merchant}
                      editing={editing}
                      input={<FieldInput value={edits.merchant ?? ""} onChangeText={(v) => setEdits((e) => ({ ...e, merchant: v }))} placeholder={t("receipt.merchant")} />}
                    />
                    <FoundRow
                      label={t("receipt.plan")}
                      value={draft.plan}
                      editing={editing}
                      input={<FieldInput value={edits.plan ?? ""} onChangeText={(v) => setEdits((e) => ({ ...e, plan: v }))} placeholder={t("receipt.plan")} />}
                    />
                    <FoundRow
                      label={t("receipt.amount")}
                      value={draft.price ? formatMoney(draft.price) : undefined}
                      editing={editing}
                      input={<FieldInput keyboardType="decimal-pad" value={edits.amount ?? ""} onChangeText={(v) => setEdits((e) => ({ ...e, amount: v }))} placeholder="0" />}
                    />
                    <FoundRow
                      label={t("receipt.billing")}
                      value={draft.cycle ? cycleLabel(draft.cycle) : undefined}
                      editing={false}
                      onPress={editing ? () => setEdits((e) => ({ ...e, cycle: draft.cycle === "YEARLY" ? "MONTHLY" : "YEARLY" })) : undefined}
                    />
                    <FoundRow
                      last
                      label={t("receipt.nextRenewal")}
                      value={draft.nextRenewalAt ? formatFullDate(draft.nextRenewalAt) : undefined}
                      editing={editing}
                      input={<FieldInput value={edits.date ?? ""} onChangeText={(v) => setEdits((e) => ({ ...e, date: v }))} placeholder="YYYY-MM-DD" />}
                    />
                  </View>
                ) : (
                  <T size={13} color={colors.muted} style={{ paddingVertical: 10 }}>{t("receipt.nothingFound")}</T>
                )}
                <T size={12} lh={1.45} color={colors.muted}>
                  {existing ? t("receipt.updatesExisting", { name: existing.name }) : t("receipt.disclaimer")}
                </T>
              </Card>
            )}
          </>
        ) : null}

        {tab === "upload" ? (
          <Card style={{ gap: 12 }}>
            <Tap onPress={pickFile} style={styles.dropZone} accessibilityLabel={t("receipt.uploadPick")}>
              <View style={styles.dropIcon}>
                <Icon name="file" size={22} color={colors.primary} />
              </View>
              <T size={15} weight="semibold" align="center">{file ? file.name : t("receipt.uploadTitle")}</T>
              <T size={12} color={colors.muted} align="center">
                {file ? `${Math.max(1, Math.round((file.size ?? 0) / 1024))} KB` : t("receipt.uploadTypes")}
              </T>
            </Tap>
            <View style={styles.note}>
              <Icon name="info" size={16} color={colors.primary} />
              <T size={12} lh={1.45} color={colors.ink3} style={{ flex: 1 }}>{t("receipt.uploadNote")}</T>
            </View>
            <SmallButton variant="outline" label={t("receipt.pasteInstead")} onPress={() => setTab("paste")} />
          </Card>
        ) : null}

        {tab === "forward" ? (
          <Card style={{ gap: 12 }}>
            <T size={16} weight="semibold">{t("receipt.forwardTitle")}</T>
            {forwardingAddress ? (
              <View style={styles.address}>
                <T size={14} weight="semibold" style={{ flex: 1 }} selectable numberOfLines={1}>{forwardingAddress}</T>
                <SmallButton label={copied ? t("common.copied") : t("common.copy")} icon={copied ? "check" : undefined} onPress={copyAddress} />
              </View>
            ) : forwardingAvailable ? (
              <>
                <T size={13} lh={1.5} color={colors.ink3}>{t("receipt.forwardEnableFirst")}</T>
                <SmallButton
                  variant="outline"
                  label={t("connect.forward.enable")}
                  onPress={() => router.push("/connect?from=profile")}
                />
              </>
            ) : (
              <T size={13} lh={1.5} color={colors.ink3}>{t("receipt.forwardUnavailable")}</T>
            )}
            {forwardingEnabled ? <T size={13} lh={1.5} color={colors.ink3}>{t("receipt.forwardBody")}</T> : null}
          </Card>
        ) : null}
      </ScrollView>
      <TopScrim />

      {keyboardOpen ? null : (
        <BottomBar>
          {tab === "paste" && backend ? (
            <PrimaryButton
              style={{ flex: 1 }}
              label={sending ? t("account.send.sending") : t("account.send.button")}
              onPress={send}
              disabled={sending || !text.trim()}
            />
          ) : tab === "paste" ? (
            <>
              <SecondaryButton style={{ flex: 1 }} label={editing ? t("common.done") : t("common.edit")} onPress={startEditing} />
              <PrimaryButton style={{ flex: 2 }} label={t("receipt.confirm")} onPress={save} disabled={!complete} />
            </>
          ) : (
            <PrimaryButton style={{ flex: 1 }} label={t("common.done")} onPress={close} />
          )}
        </BottomBar>
      )}
    </View>
  );
}

const styles = StyleSheet.create({
  screen: { flex: 1, backgroundColor: colors.canvas },
  content: { paddingHorizontal: PAGE_X, gap: 14 },
  textarea: {
    height: 96,
    paddingHorizontal: 14,
    paddingTop: 12,
    paddingBottom: 12,
    borderRadius: radius.lg,
    borderWidth: 1,
    borderColor: colors.border,
    backgroundColor: colors.fieldBg,
    color: colors.ink,
    fontFamily: fonts.regular,
    fontSize: 14,
    lineHeight: 20,
  },
  foundHead: { flexDirection: "row", alignItems: "center", justifyContent: "space-between" },
  foundRow: { flexDirection: "row", alignItems: "center", justifyContent: "space-between", gap: 12, minHeight: 44, paddingVertical: 6 },
  foundDivider: { borderBottomWidth: 1, borderBottomColor: colors.line },
  foundValue: { flexDirection: "row", alignItems: "center", gap: 6 },
  fieldInput: {
    flex: 1,
    maxWidth: 190,
    height: 36,
    paddingHorizontal: 10,
    borderRadius: 10,
    borderWidth: 1,
    borderColor: colors.border,
    backgroundColor: colors.fieldBg,
    fontFamily: fonts.semibold,
    fontSize: 14,
    color: colors.ink,
    textAlign: "right",
  },
  dropZone: {
    alignItems: "center",
    gap: 6,
    paddingVertical: 28,
    paddingHorizontal: 16,
    borderRadius: radius.xl,
    borderWidth: 1.5,
    borderStyle: "dashed",
    borderColor: colors.primaryPale,
    backgroundColor: colors.fieldBg,
  },
  dropIcon: { width: 48, height: 48, borderRadius: 24, backgroundColor: colors.primarySoft, alignItems: "center", justifyContent: "center", marginBottom: 4 },
  note: { flexDirection: "row", gap: 8, padding: 12, borderRadius: radius.lg, backgroundColor: colors.primarySoft },
  address: { flexDirection: "row", alignItems: "center", gap: 10, padding: 12, paddingLeft: 14, borderRadius: radius.lg, backgroundColor: colors.fieldBg, borderWidth: 1, borderColor: colors.border },
});
