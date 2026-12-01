import Phone from "../../modules/accessibility-capture";
import {historyRequest} from "./history";

type Setting = {name:string; active:string; revision:number; wakeProfile?:{revision:number;profile:object|null}; error?:string};
let queue=Promise.resolve();
export function syncAssistantName(changed:(name:string)=>void, requested?:string) {
  const task=queue.then(async()=>{
    const setting:Setting=await historyRequest("assistant_name",{wakeRevision:Phone.wakeProfileRevision?.(), ...(requested===undefined ? {} : {name:requested})});
    let active=Phone.assistantName();
    if (setting.name!==active) {
      try { active=await Phone.applyAssistantName(setting.name); }
      catch(error) {
        if (/offline listener does not recognize/i.test(String(error))) {
          await historyRequest("assistant_name_applied",{revision:setting.revision,unsupported:true});
          throw Error("The offline listener does not recognize that name. Choose another.");
        }
        throw error;
      }
    }
    if (setting.wakeProfile) {
      const {revision,profile}=setting.wakeProfile;
      await Phone.applyWakeProfile(revision,profile ? JSON.stringify(profile) : "");
    }
    changed(active);
    if (active!==setting.active) await historyRequest("assistant_name_applied",{revision:setting.revision,active});
    return active;
  });
  queue=task.then(()=>{},()=>{});
  return task;
}
