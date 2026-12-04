// Connect Gmail (design screen 14): what Fortis reads and never does, before the person goes to Google.
// Real Gmail access needs the Fortis server (POST /v1/connections/email/start, ARCHITECTURE.md §11.1) and
// Google's restricted-scope approval (§4, §13). Until both exist, Continue says so; nothing is marked connected.
import * as Clipboard from "expo-clipboard";
import { useRouter } from "expo-router";
import { Alert, StyleSheet, View } from "react-native";
import { Fori } from "../src/components/fori/Fori";
import { FormScreen, IconTile } from "../src/components/forms";
import { GmailLogo } from "../src/components/GmailLogo";
import { Icon } from "../src/components/Icon";
import { haptic } from "../src/components/Tap";
import { T } from "../src/components/Text";
import { IconButton, LinkButton, PrimaryButton, ScreenHeader } from "../src/components/ui";
import { useDisplayUser } from "../src/features/account/store";
import { useSubscriptions } from "../src/features/subscriptions/store";
import { t } from "../src/i18n";
import { colors } from "../src/theme";

function ListCard({ title, items, tone }: { title: string; items: string[]; tone: "yes" | "no" }) {
  const yes = tone === "yes";
  return (
    <View style={styles.card} accessible accessibilityLabel={`${title}: ${items.join(", ")}`}>
      <T size={14} weight="semibold">{title}</T>
      {items.map((item) => (
        <View key={item} style={styles.item}>
          <View style={[styles.mark, { backgroundColor: yes ? colors.primarySoft : colors.dangerSoft }]}>
            <Icon name={yes ? "check" : "close"} size={12} color={yes ? colors.primary : colors.dangerIcon} strokeWidth={2.6} />
          </View>
          <T size={14} color={colors.ink2} style={{ flex: 1 }}>{item}</T>
        </View>
      ))}
    </View>
  );
}

export default function ConnectGmail() {
  const router = useRouter();
  const { setSource } = useSubscriptions();
  const { forwardingAddress } = useDisplayUser();

  const connect = () => {
    haptic("error");
    Alert.alert(t("common.unavailableTitle"), t("gmail.unavailableBody"));
  };

  const useForwarding = async () => {
    if (!forwardingAddress) {
      Alert.alert(t("common.unavailableTitle"), t("receipt.forwardUnavailable"));
      return;
    }
    try {
      await Clipboard.setStringAsync(forwardingAddress);
    } catch {
      // Clipboard unavailable — Connect sources still shows the address.
    }
    haptic("success");
    setSource("forwarding", true);
    router.back();
  };

  return (
    <FormScreen
      footer={
        <>
          <PrimaryButton label={t("gmail.continue")} onPress={connect} />
          <LinkButton label={t("gmail.forwarding")} onPress={useForwarding} />
        </>
      }
    >
      <ScreenHeader title={t("gmail.title")} left={<IconButton icon="arrowLeft" label={t("common.back")} onPress={() => router.back()} />} />

      <View style={styles.link}>
        <Fori pose="search" size={64} accessibilityLabel={t("gmail.foriA11y")} />
        <View style={styles.dots} accessibilityElementsHidden importantForAccessibility="no-hide-descendants">
          {Array.from({ length: 5 }, (_, i) => (
            <View key={i} style={styles.dot} />
          ))}
        </View>
        <View accessibilityElementsHidden importantForAccessibility="no-hide-descendants">
          <IconTile icon="mail" logo={<GmailLogo size={32} />} size={60} radius={18} />
        </View>
      </View>

      <T size={26} weight="bold" lh={1.18} tracking={-0.02} align="center" style={{ marginTop: 22 }} accessibilityRole="header">
        {t("gmail.heading")}
      </T>
      <T size={14} lh={1.5} color={colors.ink3} align="center" style={{ marginTop: 8, paddingHorizontal: 8 }}>
        {t("gmail.body")}
      </T>

      <View style={styles.cards}>
        <ListCard title={t("gmail.readTitle")} tone="yes" items={[t("gmail.read1"), t("gmail.read2"), t("gmail.read3")]} />
        <ListCard title={t("gmail.neverTitle")} tone="no" items={[t("gmail.never1"), t("gmail.never2"), t("gmail.never3")]} />
      </View>
    </FormScreen>
  );
}

const styles = StyleSheet.create({
  link: { flexDirection: "row", alignItems: "center", justifyContent: "center", gap: 14, marginTop: 24 },
  dots: { flexDirection: "row", gap: 4 },
  dot: { width: 6, height: 6, borderRadius: 3, backgroundColor: colors.primaryPale },
  cards: { gap: 16, marginTop: 22 },
  card: {
    backgroundColor: colors.white,
    borderRadius: 24,
    paddingVertical: 16,
    paddingHorizontal: 16,
    gap: 12,
    borderWidth: 1,
    borderColor: colors.line,
    boxShadow: "0px 2px 8px rgba(17, 24, 39, 0.03)",
  },
  item: { flexDirection: "row", alignItems: "center", gap: 10 },
  mark: { width: 24, height: 24, borderRadius: 12, alignItems: "center", justifyContent: "center" },
});
