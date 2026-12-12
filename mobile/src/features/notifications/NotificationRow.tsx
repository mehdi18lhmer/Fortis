import { StyleSheet, View } from "react-native";
import { Icon, type IconName } from "../../components/Icon";
import { FortisMark } from "../../components/Logo";
import { Tap } from "../../components/Tap";
import { T } from "../../components/Text";
import { LetterTile } from "../../components/ui";
import { t } from "../../i18n";
import { formatAgo } from "../../lib/format";
import { colors, PAGE_X } from "../../theme";
import { tileFor } from "../subscriptions/present";

export function NotificationRow({ title, body, createdAt, unread, merchant, icon, onPress }: {
  title: string; body: string; createdAt: string; unread: boolean; merchant?: string; icon?: IconName;
  onPress: () => void;
}) {
  const when = Number.isFinite(Date.parse(createdAt)) ? formatAgo(createdAt) : "";
  return <Tap onPress={onPress} pressScale={0.99} haptics="selection" style={styles.row}
    accessibilityRole="button" accessibilityLabel={`${title}${when ? ` · ${when}` : ""}. ${body}${unread ? `. ${t("alerts.unread")}` : ""}`}>
    <View style={styles.avatar} accessibilityElementsHidden importantForAccessibility="no-hide-descendants">
      {merchant ? <LetterTile {...tileFor({ merchant })} size={52} radius={26} fontSize={20} />
        : <View style={styles.fortis}>{icon ? <Icon name={icon} size={24} color={colors.primary} /> : <FortisMark size={28} />}</View>}
      {unread ? <View style={styles.unread} /> : null}
    </View>
    <View style={styles.copy}>
      <T size={15} lh={1.45}>
        <T size={15} weight={unread ? "semibold" : "medium"}>{title}</T>
        {when ? <T size={14} color={colors.muted}>{` · ${when}`}</T> : null}
      </T>
      <T size={15} lh={1.5} color={colors.ink2}>{body}</T>
    </View>
  </Tap>;
}

const styles = StyleSheet.create({
  row: { flexDirection: "row", alignItems: "flex-start", gap: 16, paddingVertical: 24, paddingHorizontal: PAGE_X,
    marginHorizontal: -PAGE_X, borderBottomWidth: 1, borderBottomColor: colors.line },
  avatar: { width: 52, height: 52, flexShrink: 0, marginTop: 2 },
  fortis: { width: 52, height: 52, borderRadius: 26, alignItems: "center", justifyContent: "center", backgroundColor: colors.primarySoft },
  unread: { position: "absolute", end: -1, top: -1, width: 10, height: 10, borderRadius: 5,
    backgroundColor: colors.primary, borderWidth: 2, borderColor: colors.white },
  copy: { flex: 1, minWidth: 0, gap: 4 },
});
