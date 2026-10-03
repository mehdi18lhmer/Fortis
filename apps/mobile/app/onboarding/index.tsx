// Onboarding — phone → CIN → selfie + liveness → e-signature → account creation (ARCHITECTURE.md §2.3, §6.2).
import { Text, View } from "react-native";

export default function Onboarding() {
  return (
    <View style={{ flex: 1, padding: 24 }}>
      <Text style={{ fontSize: 22, fontWeight: "600" }}>Bienvenue chez Fortis</Text>
      {/* TODO: phone verification, CIN, selfie + liveness, e-signature */}
    </View>
  );
}
