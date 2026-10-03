// Cards — virtual/physical cards, freeze, limits, controls (§6.6)
import { StyleSheet, Text, View } from "react-native";
import { t } from "../../src/i18n";

export default function Screen() {
  return (
    <View style={styles.container}>
      <Text style={styles.title}>{t("tabs.cards")}</Text>
      {/* TODO: card list, freeze/unfreeze, limits, online/contactless/international toggles */}
    </View>
  );
}

const styles = StyleSheet.create({
  container: { flex: 1, padding: 24 },
  title: { fontSize: 22, fontWeight: "600" },
});
