// One subscription card from the Fortis API (§18 step 10): merchant, amount, cycle, renewal + its source,
// evidence, usage coverage and one safe next step — every unknown said as unknown.
import type { ApiSubscription } from "@fortis/contracts";
import { StyleSheet, View } from "react-native";
import { Tap } from "../../components/Tap";
import { T } from "../../components/Text";
import { LetterTile, Tag } from "../../components/ui";
import { getLocale, t, useLanguage } from "../../i18n";
import { formatDay } from "../../lib/format";
import { colors, radius, shadow } from "../../theme";
import { tileFor } from "../subscriptions/present";
import { coverageText, evidenceText, monthlyText, priceText, reminderText, renewalText, safeAction, stateText, toLocalDate } from "./labels";

export const day = (iso: string) => formatDay(toLocalDate(iso));

export function AccountSubscriptionCard({ sub, onPress }: { sub: ApiSubscription; onPress: () => void }) {
  useLanguage(); // re-render when the language changes
  const locale = getLocale();
  const name = sub.plan ? `${sub.merchant} · ${sub.plan}` : sub.merchant;
  const price = priceText(sub, t, locale);
  const renewal = renewalText(sub, t, day);
  const monthly = monthlyText(sub, t, locale);
  const reminder = reminderText(sub, t, day);
  const action = safeAction(sub);

  return (
    <Tap
      onPress={onPress}
      pressScale={0.98}
      haptics="selection"
      style={styles.card}
      accessibilityRole="link"
      accessibilityLabel={`${name}, ${price}, ${renewal}`}
    >
      <View style={styles.top}>
        <LetterTile {...tileFor({ merchant: sub.merchant, name })} />
        <View style={{ flex: 1, minWidth: 0, gap: 2 }}>
          <T size={15} weight="semibold" numberOfLines={1}>{name}</T>
          <T size={13} color={colors.ink2}>{price}</T>
          {monthly ? <T size={12} color={colors.muted}>{monthly}</T> : null}
        </View>
      </View>

      <View style={{ gap: 2 }}>
        <T size={12} color={sub.nextRenewal ? colors.ink2 : colors.muted}>{renewal}</T>
        {reminder ? <T size={12} color={colors.muted}>{reminder}</T> : null}
      </View>

      <View style={styles.tags}>
        <Tag label={stateText(sub, t)} />
        <Tag label={evidenceText(sub, t)} />
        <Tag label={coverageText(sub, t)} />
      </View>

      <T size={12} weight="semibold" color={action === "NOTHING_TO_DO" || action === "REMINDER_SET" ? colors.muted : colors.primary}>
        {t(`account.action.${action}`)}
      </T>
    </Tap>
  );
}

const styles = StyleSheet.create({
  card: {
    backgroundColor: colors.white,
    borderRadius: radius.card,
    borderWidth: 1,
    borderColor: colors.line,
    boxShadow: shadow.card,
    paddingVertical: 14,
    paddingHorizontal: 16,
    gap: 10,
  },
  top: { flexDirection: "row", alignItems: "center", gap: 12 },
  tags: { flexDirection: "row", flexWrap: "wrap", gap: 6 },
});
