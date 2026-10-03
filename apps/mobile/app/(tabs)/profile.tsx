// Profile — language, security, support (§2.3)
import { StyleSheet, Text, View } from "react-native";
import { t } from "../../src/i18n";

export default function Screen() {
  return (
    <View style={styles.container}>
      <Text style={styles.title}>{t("tabs.profile")}</Text>
      {/* TODO: language (ar/fr/en), security settings, support, notifications */}
    </View>
  );
}

const styles = StyleSheet.create({
  container: { flex: 1, padding: 24 },
  title: { fontSize: 22, fontWeight: "600" },
});
