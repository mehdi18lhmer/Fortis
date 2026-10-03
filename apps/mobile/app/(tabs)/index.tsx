// Home — balance, recent transactions, AI insights (ARCHITECTURE.md §2.2)
import { StyleSheet, Text, View } from "react-native";
import { t } from "../../src/i18n";

export default function Screen() {
  return (
    <View style={styles.container}>
      <Text style={styles.title}>{t("home.balance")}</Text>
      {/* TODO: balance from GET /v1/me/account, transactions, AI insights, AI assistant entry */}
    </View>
  );
}

const styles = StyleSheet.create({
  container: { flex: 1, padding: 24 },
  title: { fontSize: 22, fontWeight: "600" },
});
