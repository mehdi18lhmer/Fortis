// Pay — transfers, bills, mobile top-up (§6.5)
import { StyleSheet, Text, View } from "react-native";
import { t } from "../../src/i18n";

export default function Screen() {
  return (
    <View style={styles.container}>
      <Text style={styles.title}>{t("tabs.pay")}</Text>
      {/* TODO: transfer flow with step-up auth, bill payments, mobile top-up */}
    </View>
  );
}

const styles = StyleSheet.create({
  container: { flex: 1, padding: 24 },
  title: { fontSize: 22, fontWeight: "600" },
});
