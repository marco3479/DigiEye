import {scriptStep} from "./phone-scripts.mjs";

// Reconstruct only interpreter state. Previously executed phone calls are
// compared with their recorded requests and supplied with their saved receipts.
export async function cloudScript(input) {
  if (input.action==="close") return {done:true};
  const past=input.steps ?? [];
  if (!["start","replay"].includes(input.action) || !Array.isArray(past) || past.length>32) throw Error("Invalid script continuation.");
  let step=await scriptStep({action:"start",code:input.code});
  const id=step.id;
  try {
    for (const item of past) {
      if (step.done || JSON.stringify(step.call)!==JSON.stringify(item.call)) throw Error("The script changed during replay. Previously completed actions were preserved.");
      step=await scriptStep({action:"next",id,step:step.step,receipt:item.receipt,failure:item.failure});
    }
    return {...step,replay:true};
  } finally {if(id) await scriptStep({action:"close",id});}
}
