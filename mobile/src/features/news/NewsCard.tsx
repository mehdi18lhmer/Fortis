// "News" on a subscription: recent articles the Research Agent found about the provider (ADR 0018). Each one shows its
// site and publication date and opens the article; Fortis shows only the title and a short quote. Context only.
import * as WebBrowser from "expo-web-browser";
import { useEffect, useRef, useState } from "react";
import { ActivityIndicator, View } from "react-native";
import { ApiError, type ApiSession } from "../../api/client";
import { useRemote } from "../../api/useRemote";
import { haptic, Tap } from "../../components/Tap";
import { T } from "../../components/Text";
import { Card, SmallButton } from "../../components/ui";
import { t } from "../../i18n";
import { colors } from "../../theme";
import { day } from "../account-subscriptions/AccountSubscriptionCard";
import { ErrorBox } from "../account-subscriptions/AccountSection";
import { canStart, fetchNews, requestNews, sourceLine, statusText } from "./api";

const POLL_MS = 4_000;
const POLL_LIMIT_MS = 3 * 60_000; // a search takes ~20-90 s; stop polling after 3 minutes

export function NewsCard({ session, subscriptionId }: { session: ApiSession; subscriptionId: string }) {
  const remote = useRemote((signal) => fetchNews(session, subscriptionId, signal), [session, subscriptionId]);
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState<string | null>(null);
  const pollingSince = useRef<number | null>(null);
  const news = remote.data;
  const checking = news?.status === "CHECKING";

  // While the server is searching, re-read every few seconds (for at most a few minutes).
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
      await requestNews(session, subscriptionId);
      haptic("success");
      pollingSince.current = Date.now();
    } catch (error) {
      haptic("error");
      setMessage(error instanceof ApiError && error.status === 429 ? t("news.tooMany") : t("news.startError"));
    } finally {
      remote.reload();
      setBusy(false);
    }
  }

  return (
    <Card>
      <View style={{ gap: 10 }}>
        <T size={15} weight="semibold" accessibilityRole="header">{t("news.title")}</T>
        {remote.loading ? <ActivityIndicator color={colors.primary} /> : null}
        {remote.error && !news ? <ErrorBox error={remote.error} onRetry={remote.reload} /> : null}
        {news ? (
          <>
            <View style={{ flexDirection: "row", alignItems: "center", gap: 8 }}>
              {checking ? <ActivityIndicator size="small" color={colors.primary} /> : null}
              <T size={13} color={colors.ink2} style={{ flex: 1 }} accessibilityLiveRegion="polite">{statusText(news, t, day)}</T>
            </View>

            {news.items.map((item) => (
              <Tap
                key={item.url}
                onPress={() => void WebBrowser.openBrowserAsync(item.url)}
                accessibilityRole="link"
                accessibilityLabel={t("news.open", { title: item.title, site: item.sourceDomain })}
              >
                <View style={{ gap: 3, paddingVertical: 4 }}>
                  <T size={14} weight="semibold" color={colors.ink}>{item.title}</T>
                  <T size={12} color={colors.primary}>{sourceLine(item, t, day)}</T>
                  <T size={12} color={colors.ink2} numberOfLines={3}>{`“${item.quote}”`}</T>
                </View>
              </Tap>
            ))}

            {news.items.length > 0 ? <T size={12} color={colors.muted}>{t("news.contextOnly")}</T> : null}
            {message ? <T size={13} color={colors.danger}>{message}</T> : null}

            {canStart(news) ? (
              <View style={{ flexDirection: "row" }}>
                <SmallButton
                  variant="outline"
                  compact
                  label={news.status === "NOT_CHECKED" ? t("news.start") : t("news.again")}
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
