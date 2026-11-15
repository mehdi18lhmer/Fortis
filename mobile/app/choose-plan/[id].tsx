// "Which plan do you have?" — a native form sheet. Fortis needs the real plan
// before it gives any advice about a subscription.
import { useLocalSearchParams, useRouter } from "expo-router";
import { useState } from "react";
import { StyleSheet, View } from "react-native";
import { useSafeAreaInsets } from "react-native-safe-area-context";
import { Icon } from "../../src/components/Icon";
import { haptic, Tap } from "../../src/components/Tap";
import { T } from "../../src/components/Text";
import { LetterTile, PrimaryButton } from "../../src/components/ui";
import { PLAN_CATALOG } from "../../src/features/subscriptions/mockData";
import { tileFor } from "../../src/features/subscriptions/present";
import { useSubscription, useSubscriptions } from "../../src/features/subscriptions/store";
import { t } from "../../src/i18n";
import { cycleLabel, formatMoney } from "../../src/lib/format";
import { colors, PAGE_X, radius } from "../../src/theme";

export default function ChoosePlan() {
  const router = useRouter();
  const insets = useSafeAreaInsets();
  const { id } = useLocalSearchParams<{ id: string }>();
  const sub = useSubscription(id);
  const { choosePlan, keepPlan } = useSubscriptions();
  const options = (id && PLAN_CATALOG[id]) || [];
  const [selected, setSelected] = useState<string | undefined>(() => options.find((o) => o.name === sub?.plan)?.id);

  if (!sub) return null;
  const tile = tileFor(sub);

  const confirm = () => {
    const option = options.find((o) => o.id === selected);
    haptic("success");
    if (option) choosePlan(sub.id, option);
    else keepPlan(sub.id);
    router.back();
  };

  return (
    <View style={[styles.sheet, { paddingBottom: Math.max(insets.bottom, 16) + 8 }]}>
      <View style={styles.head}>
        <LetterTile {...tile} size={44} />
        <View style={{ flex: 1, gap: 2 }}>
          <T size={18} weight="semibold" accessibilityRole="header">{t("insights.planQuestion", { name: sub.merchant })}</T>
          <T size={13} lh={1.4} color={colors.muted}>{t("plan.body")}</T>
        </View>
      </View>

      <View style={{ gap: 8 }} accessibilityRole="radiogroup">
        {options.length === 0 ? (
          <T size={14} color={colors.ink3}>{t("plan.none", { plan: sub.plan || sub.name })}</T>
        ) : (
          options.map((option) => {
            const on = option.id === selected;
            return (
              <Tap
                key={option.id}
                onPress={() => setSelected(option.id)}
                haptics="selection"
                pressScale={0.98}
                style={[styles.option, on && styles.optionOn]}
                accessibilityRole="radio"
                accessibilityState={{ checked: on }}
                accessibilityLabel={`${option.name}, ${formatMoney(option.price)}`}
              >
                <View style={{ flex: 1, gap: 2 }}>
                  <T size={15} weight="semibold">{option.name}</T>
                  <T size={12} color={colors.muted}>{`${formatMoney(option.price)} · ${cycleLabel(option.cycle)}`}</T>
                </View>
                <View style={[styles.radio, on && styles.radioOn]}>{on ? <Icon name="check" size={14} color={colors.white} strokeWidth={2.6} /> : null}</View>
              </Tap>
            );
          })
        )}
      </View>

      {options.length > 0 ? <T size={12} color={colors.muted} align="center">{t("plan.demoPrices", { name: sub.merchant })}</T> : null}

      <PrimaryButton label={t("plan.confirm")} onPress={confirm} disabled={options.length > 0 && !selected} />
    </View>
  );
}

const styles = StyleSheet.create({
  sheet: { paddingHorizontal: PAGE_X, paddingTop: 28, gap: 18, backgroundColor: colors.white },
  head: { flexDirection: "row", alignItems: "center", gap: 12 },
  option: {
    flexDirection: "row",
    alignItems: "center",
    gap: 12,
    padding: 14,
    borderRadius: radius.xl,
    borderWidth: 1.5,
    borderColor: colors.border,
    backgroundColor: colors.white,
  },
  optionOn: { borderColor: colors.primary, backgroundColor: colors.primarySoft },
  radio: { width: 24, height: 24, borderRadius: 12, borderWidth: 1.5, borderColor: colors.border, alignItems: "center", justifyContent: "center" },
  radioOn: { backgroundColor: colors.primary, borderColor: colors.primary },
});
