// End of account setup: "You're all set!". Fori cheers, confetti falls once, and a checklist shows what
// is actually switched on — nothing is claimed that isn't (ARCHITECTURE.md §0.5, §21.8): the demo Gmail
// connection is tagged "Demo", and phone usage is offered only on Android (§4).
import { useRouter } from "expo-router";
import { Platform, StyleSheet, View } from "react-native";
import { Confetti } from "../../src/components/Confetti";
import { Fori } from "../../src/components/fori/Fori";
import { FormScreen } from "../../src/components/forms";
import { Icon, type IconName } from "../../src/components/Icon";
import { ZelligePattern } from "../../src/components/setup";
import { T } from "../../src/components/Text";
import { LinkButton, PrimaryButton } from "../../src/components/ui";
import { useAccount } from "../../src/features/account/store";
import { useSubscriptions } from "../../src/features/subscriptions/store";
import { t } from "../../src/i18n";
import { colors, shadow } from "../../src/theme";

interface Item {
  key: string;
  done: boolean;
  /** Shown in the grey circle while not done. */
  icon: IconName;
  label: string;
  tag?: string;
  action?: { label: string; onPress: () => void };
}

function ChecklistRow({ item }: { item: Item }) {
  return (
    <View style={styles.row} accessible={!item.action} accessibilityLabel={item.label}>
      <View style={[styles.mark, item.done ? styles.markDone : styles.markTodo]}>
        <Icon name={item.done ? "check" : item.icon} size={item.done ? 13 : 14} color={item.done ? colors.white : colors.muted} strokeWidth={item.done ? 3 : 2} />
      </View>
      <T size={14} weight="medium" color={item.done ? colors.ink : colors.ink3} style={{ flexShrink: 1 }}>
        {item.label}
      </T>
      {item.tag ? (
        <View style={styles.tag}>
          <T size={11} weight="semibold" color={colors.primaryPressed}>{item.tag}</T>
        </View>
      ) : null}
      <View style={{ flex: 1 }} />
      {item.action ? <LinkButton label={item.action.label} onPress={item.action.onPress} /> : null}
    </View>
  );
}

export default function AllSet() {
  const router = useRouter();
  const { interests } = useAccount();
  const { state } = useSubscriptions();
  const { sources } = state;
  const watchingEmail = sources.gmail || sources.forwarding;

  const items: Item[] = [
    { key: "account", done: true, icon: "user", label: t("done.account") },
    sources.gmail
      ? { key: "email", done: true, icon: "mail", label: t("done.gmail"), tag: t("done.demo") }
      : sources.forwarding
        ? { key: "email", done: true, icon: "mail", label: t("done.forwarding") }
        : { key: "email", done: false, icon: "mail", label: t("done.noEmail"), action: { label: t("common.connect"), onPress: () => router.push("/connect-gmail") } },
    interests.length > 0
      ? { key: "interests", done: true, icon: "sparkle", label: t("done.interests", { count: interests.length }) }
      : { key: "interests", done: false, icon: "sparkle", label: t("done.noInterests"), action: { label: t("done.pick"), onPress: () => router.push("/interests?from=done") } },
  ];
  // iPhone doesn't let apps see other apps' usage, so the row only exists on Android.
  if (Platform.OS === "android") {
    items.push(
      sources.appUsage
        ? { key: "usage", done: true, icon: "phone", label: t("done.usageOn") }
        : { key: "usage", done: false, icon: "phone", label: t("done.usage"), action: { label: t("done.turnOn"), onPress: () => router.push("/app-usage") } },
    );
  }

  return (
    <View style={{ flex: 1 }}>
      <FormScreen
        decoration={<ZelligePattern height={420} />}
        footer={<PrimaryButton label={t("done.goHome")} icon="arrowRight" onPress={() => router.replace("/home")} />}
      >
        <View style={styles.hero}>
          <View>
            <Fori pose="cheer" size={132} accessibilityLabel={t("done.foriA11y")} />
            <View style={styles.badge} accessibilityElementsHidden importantForAccessibility="no-hide-descendants">
              <Icon name="check" size={18} color={colors.white} strokeWidth={3} />
            </View>
          </View>
        </View>

        <T size={28} weight="bold" tracking={-0.02} align="center" style={{ marginTop: 34 }} accessibilityRole="header">
          {t("done.title")}
        </T>
        <T size={14} lh={1.5} color={colors.ink3} align="center" style={styles.body}>
          {watchingEmail ? t("done.body") : t("done.bodyNoEmail")}
        </T>

        <View style={styles.card} accessibilityLabel={t("done.listA11y")}>
          {items.map((item) => (
            <ChecklistRow key={item.key} item={item} />
          ))}
        </View>
      </FormScreen>
      <Confetti />
    </View>
  );
}

const styles = StyleSheet.create({
  hero: { alignItems: "center", marginTop: 56 },
  badge: {
    position: "absolute",
    right: -6,
    bottom: -4,
    width: 36,
    height: 36,
    borderRadius: 18,
    backgroundColor: colors.primary,
    borderWidth: 3,
    borderColor: colors.white,
    alignItems: "center",
    justifyContent: "center",
    boxShadow: shadow.primary,
  },
  body: { marginTop: 8, paddingHorizontal: 12 },
  card: {
    marginTop: 22,
    paddingVertical: 6,
    paddingHorizontal: 14,
    borderRadius: 20,
    backgroundColor: colors.white,
    borderWidth: 1,
    borderColor: colors.line,
    boxShadow: shadow.card,
  },
  row: { flexDirection: "row", alignItems: "center", gap: 10, minHeight: 44 },
  mark: { width: 24, height: 24, borderRadius: 12, alignItems: "center", justifyContent: "center" },
  markDone: { backgroundColor: colors.primary },
  markTodo: { backgroundColor: colors.chipMuted },
  tag: { paddingHorizontal: 7, paddingVertical: 2, borderRadius: 7, backgroundColor: colors.primarySoft },
});
