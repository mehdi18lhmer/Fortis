// "Official price" on a subscription: what the Research Agent verified on the provider's own site, and
// how the user's price compares. Prices seen only in search snippets are counted, never shown as fact.
import * as WebBrowser from "expo-web-browser";
import { useEffect, useRef, useState } from "react";
import { ActivityIndicator, View } from "react-native";
import { ApiError, type ApiSession } from "../../api/client";
import { useRemote } from "../../api/useRemote";
import { haptic, Tap } from "../../components/Tap";
import { T } from "../../components/Text";
import { Card, SmallButton } from "../../components/ui";
import { getLocale, t } from "../../i18n";
import { colors } from "../../theme";
import { day } from "../account-subscriptions/AccountSubscriptionCard";
import { ErrorBox } from "../account-subscriptions/AccountSection";
import { canStart, changeText, comparisonText, fetchPriceCheck, officialPriceText, requestPriceCheck, statusText, vatText } from "./api";

const POLL_MS = 4_000;
const POLL_LIMIT_MS = 3 * 60_000; // a lookup takes ~10-70 s; stop polling after 3 minutes

export function PriceCheckCard({ session, subscriptionId }: { session: ApiSession; subscriptionId: string }) {
  const remote = useRemote((signal) => fetchPriceCheck(session, subscriptionId, signal), [session, subscriptionId]);
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState<string | null>(null);
  const pollingSince = useRef<number | null>(null);
  const check = remote.data;
  const checking = check?.status === "CHECKING";

  // While the server is checking, re-read every few seconds (for at most a few minutes).
  useEffect(() => {
    if (!checking) {
      pollingSince.current = null;
      return;
    }
    pollingSince.current ??= Date.now();
    if (Date.now() - pollingSince.current > POLL_LIMIT_MS) return;
    const timer = setTimeout(remote.reload, POLL_MS);
    return () => clearTimeout(timer);
  }, [checking, remote.reload, remote.data]);

  async function start() {
    if (busy) return;
    setBusy(true);
    setMessage(null);
    try {
      await requestPriceCheck(session, subscriptionId);
      haptic("success");
      pollingSince.current = Date.now();
    } catch (error) {
      haptic("error");
      setMessage(error instanceof ApiError && error.status === 429 ? t("priceCheck.tooMany") : t("priceCheck.startError"));
    } finally {
      remote.reload();
      setBusy(false);
    }
  }

  const locale = getLocale();
  const comparison = check ? comparisonText(check, t, locale) : null;
  const change = check ? changeText(check, t, locale, day) : null;
  const vat = check ? vatText(check, t, locale, day) : null;

  return (
    <Card>
      <View style={{ gap: 10 }}>
        <T size={15} weight="semibold" accessibilityRole="header">{t("priceCheck.title")}</T>
        {remote.loading ? <ActivityIndicator color={colors.primary} /> : null}
        {remote.error && !check ? <ErrorBox error={remote.error} onRetry={remote.reload} /> : null}
        {check ? (
          <>
            <View style={{ flexDirection: "row", alignItems: "center", gap: 8 }}>
              {checking ? <ActivityIndicator size="small" color={colors.primary} /> : null}
              <T size={13} color={colors.ink2} style={{ flex: 1 }} accessibilityLiveRegion="polite">{statusText(check, t)}</T>
            </View>

            {change ? (
              <View style={{ backgroundColor: colors.primarySoft, borderRadius: 12, padding: 10 }} accessibilityLiveRegion="polite">
                <T size={13} color={colors.ink}>{change}</T>
              </View>
            ) : null}

            {check.officialPrices.map((p) => (
              <View key={`${p.plan}-${p.amount}-${p.billingCycle}`} style={{ gap: 2 }}>
                <View style={{ flexDirection: "row", justifyContent: "space-between", gap: 8 }}>
                  <T size={14} weight={p.matchesYourPlan ? "semibold" : "regular"} style={{ flex: 1 }}>
                    {p.matchesYourPlan ? `${p.plan} · ${t("priceCheck.yourPlan")}` : p.plan}
                  </T>
                  <T size={14} weight="semibold">{officialPriceText(p, t, locale)}</T>
                </View>
              </View>
            ))}

            {check.officialPrices.length > 0 ? (
              <Tap
                onPress={() => void WebBrowser.openBrowserAsync(check.officialPrices[0].sourceUrl)}
                accessibilityRole="link"
                accessibilityLabel={t("priceCheck.openSource", { site: check.officialPrices[0].sourceDomain })}
              >
                <T size={12} color={colors.primary}>
                  {t("priceCheck.source", { site: check.officialPrices[0].sourceDomain, date: check.checkedAt ? day(check.checkedAt) : "" })}
                </T>
              </Tap>
            ) : null}

            {comparison ? <T size={13} color={colors.ink}>{comparison}</T> : null}
            {vat && check.countryVat ? (
              <Tap
                onPress={() => void WebBrowser.openBrowserAsync(check.countryVat!.sourceUrl)}
                accessibilityRole="link"
                accessibilityLabel={t("priceCheck.openSource", { site: check.countryVat.sourceDomain })}
              >
                <T size={12} color={colors.ink2}>{vat}</T>
              </Tap>
            ) : null}
            {check.unverifiedFindings > 0 ? (
              <T size={12} color={colors.muted}>{t("priceCheck.unverified", { count: check.unverifiedFindings })}</T>
            ) : null}
            {message ? <T size={13} color={colors.danger}>{message}</T> : null}

            {canStart(check.status) ? (
              <View style={{ flexDirection: "row" }}>
                <SmallButton
                  variant="outline"
                  compact
                  label={check.status === "NOT_CHECKED" ? t("priceCheck.start") : t("priceCheck.again")}
                  onPress={() => void start()}
                  disabled={busy}
                />
              </View>
            ) : null}
          </>
        ) : null}
      </View>
    </Card>
  );
}
