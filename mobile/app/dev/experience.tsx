// Development-only layout preview. No live Vapi call, microphone access, or consent changes.
// scene = welcome (default) | waiting | call | chat; call accepts speaking=1 (with a DEMO caption). The chat scene shows DEMO messages only, so the
// conversation layout can be checked without an account; it never talks to the backend.
import { Redirect, useLocalSearchParams, useRouter } from "expo-router";
import { ScrollView, StyleSheet, View } from "react-native";
import { useState } from "react";
import { useSafeAreaInsets } from "react-native-safe-area-context";
import { ForiWelcome, ForiCallStage, ForiWaiting, TypingDots } from "../../src/components/fori/experience";
import { Bubble, TopBar } from "../../src/components/fori/chatParts";
import { T } from "../../src/components/Text";
import type { ChatItem } from "../../src/features/chat/conversation";
import { colors } from "../../src/theme";

/** DEMO conversation for the layout preview — not real data. */
const DEMO_CHAT: ChatItem[] = [
  { id: "u1", role: "user", text: "How much do I pay each month? (demo)" },
  { id: "f1", role: "fori", text: "You pay **189 MAD** a month for **4 subscriptions** (demo).", tools: ["chat.tools.subscriptions", "chat.tools.spending"],
    actions: [{ type: "CHECK_OFFICIAL_PRICE", subscriptionId: "demo", label: "Spotify", count: null }] },
  { id: "w1", role: "work", provider: "Spotify", state: "working" },
];

function DemoChat({ onClose }: { onClose: () => void }) {
  const insets = useSafeAreaInsets();
  return <View style={styles.screen}>
    <ScrollView contentContainerStyle={[styles.content, { paddingTop: insets.top + 128 }]}>
      <T size={12} color={colors.danger} align="center" style={{ marginBottom: 12 }}>DEMO DATA — layout preview only</T>
      <View style={{ gap: 12 }}>
        {DEMO_CHAT.map(item => <Bubble key={item.id} item={item} onAction={() => undefined} />)}
        <TypingDots label="Fori is writing (demo)" />
      </View>
    </ScrollView>
    <TopBar status={{ icon: "search", key: "chat.status.checking" }} onMenu={onClose} onNewChat={onClose} onClose={onClose} top={insets.top + 8} />
  </View>;
}

export default function ExperiencePreview() {
  const { scene, speaking }=useLocalSearchParams<{scene?: string; speaking?: string}>();
  const router=useRouter();
  const [muted,setMuted]=useState(false);const [captions,setCaptions]=useState(true);
  const close=()=>router.canGoBack()?router.back():router.replace("/home");
  if(!__DEV__) return <Redirect href="/home" />;
  if(scene==="waiting") return <ForiWaiting />;
  if(scene==="chat") return <DemoChat onClose={close} />;
  if(scene==="call") return <View style={{flex:1}}><ForiCallStage state="live" speaking={speaking==="1"} caption={speaking==="1"?"You pay 189 MAD a month for 4 subscriptions. (demo caption)":""} muted={muted} captions={captions} onMute={()=>setMuted(v=>!v)} onCaptions={()=>setCaptions(v=>!v)} onEnd={close} onPrivacy={()=>router.push("/privacy")} /></View>;
  return <ForiWelcome onContinue={close} onClose={close} />;
}

const styles = StyleSheet.create({
  screen: { flex: 1, backgroundColor: colors.white },
  content: { paddingHorizontal: 16, paddingBottom: 40 },
});
