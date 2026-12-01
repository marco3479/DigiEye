import Phone from "../../modules/accessibility-capture";

const packages: Record<string,string[]> = {
  whatsapp:["com.whatsapp","com.whatsapp.w4b"], gmail:["com.google.android.gm"],
  facebook:["com.facebook.katana"], messenger:["com.facebook.orca"],
  instagram:["com.instagram.android"], x:["com.twitter.android","com.twitter.android.lite"],
};

export async function readApp(app:string, action:string, handsFree:boolean, current:()=>boolean) {
  if (!Object.hasOwn(packages,app)) return "Unknown app.";
  const available = () => current() && !Phone.isPhoneLocked();
  if (!available()) return "Unlock the phone to read personal apps.";
  if (action === "previews") return Phone.phoneAction("app_notifications",JSON.stringify({app}));
  if (action !== "open_read") return "Unknown app action.";
  if (!handsFree || !await Phone.isServiceEnabled()) return "Enable hands-free and DigiEye screen assistance to read the app.";
  if (!available()) return "App reading stopped.";
  const read = async () => {
    try {
      const json=await Phone.screenAction("read","{}");
      const screen=JSON.parse(json);
      if (available() && packages[app].includes(screen.app) && screen.items?.length) return json;
    } catch { /* Window transitions can temporarily leave the accessibility tree empty. */ }
  };
  const visible=await read();
  if (visible) return visible;
  if (!available()) return "App reading stopped.";
  const receipt = await Phone.phoneAction("apps",JSON.stringify({action:"open",name:app}));
  if (!receipt.startsWith("Opening ")) return receipt;
  for (let attempt=0;attempt<8;attempt++) {
    await Phone.waitForVoiceTimer(250);
    if (!available()) return "App reading stopped.";
    const result=await read();
    if (result) return result;
  }
  return "Opened "+app+" but could not verify readable content. Check the screen again; sign-in or an unlock may be needed.";
}
