// Development-only layout preview. No live Vapi call, microphone access, or consent changes.
import { Redirect, useLocalSearchParams, useRouter } from "expo-router";
import { ForiWelcome, ForiCallStage, ForiWaiting } from "../../src/components/fori/experience";
import { View } from "react-native";
import { useState } from "react";

export default function ExperiencePreview() {
  const { scene }=useLocalSearchParams<{scene?: string}>();
  const router=useRouter();
  const [muted,setMuted]=useState(false);const [captions,setCaptions]=useState(true);
  const close=()=>router.canGoBack()?router.back():router.replace("/home");
  if(!__DEV__) return <Redirect href="/home" />;
  if(scene==="waiting") return <ForiWaiting />;
  if(scene==="call") return <View style={{flex:1}}><ForiCallStage state="live" speaking={false} caption="" muted={muted} captions={captions} onMute={()=>setMuted(v=>!v)} onCaptions={()=>setCaptions(v=>!v)} onEnd={close} onPrivacy={()=>router.push("/privacy")} /></View>;
  return <ForiWelcome onContinue={close} onClose={close} />;
}
