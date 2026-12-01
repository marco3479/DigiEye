import {features,makeProfile} from "./wake-features.mjs";
const el=id=>document.getElementById(id);
const phrases=["Hey Moto","Hey Moto","Hey Moto","Hey Mona"];
const local=location.hostname==="127.0.0.1" && location.port==="19347";
let revision=0;
if(!local){
  el("record").disabled=true;
  try {
    const r=await fetch("/calibration-status",{method:"POST",headers:{"Content-Type":"application/json"},body:"{}"});if(!r.ok)throw Error();
    const state=await r.json();revision=state.revision;el("record").disabled=false;
  } catch {el("status").textContent="Open this recorder from Settings in the paired admin companion.";}
}
let samples=[], profile, stream,ctx, busy=false, generation=0;
el("privacy").textContent=local?"Audio stays in memory. Save keeps a pronunciation profile privately on this Mac.":"Audio stays in this browser’s memory. Save sends the pronunciation profile to the paired DigiEye service for Moto.";
function stop(){stream?.getTracks().forEach(t=>t.stop());stream=null;if(ctx)void ctx.close().catch(()=>{});ctx=null;}
addEventListener("pagehide",()=>{generation++;stop();});
function tone(audio,hz){
  const o=audio.createOscillator(),g=audio.createGain();o.frequency.value=hz;g.gain.value=.11;o.connect(g);g.connect(audio.destination);o.start();o.stop(audio.currentTime+.10);
}
const wait=ms=>new Promise(r=>setTimeout(r,ms));
function reset(){samples=[];profile=null;el("record").hidden=false;el("record").disabled=false;el("reset").hidden=true;el("save").hidden=true;el("phrase").textContent="Sample 1 of 4 · Hey Moto";el("record").textContent="Record “Hey Moto”";el("status").textContent="Ready for the first example.";}
el("reset").onclick=reset;
el("record").onclick=async()=>{
  if(busy)return;busy=true;const ticket=++generation;el("record").disabled=true;el("reset").disabled=true;
  try{
    ctx=new AudioContext();await ctx.resume();stream=await navigator.mediaDevices.getUserMedia({audio:{echoCancellation:false,noiseSuppression:false,autoGainControl:false},video:false});
    if(ticket!==generation)return;
    const audio=ctx,source=audio.createMediaStreamSource(stream),node=audio.createScriptProcessor(1024,1,1),silent=audio.createGain();silent.gain.value=0;
    const data=[];let capturing=false;
    node.onaudioprocess=e=>{if(capturing)data.push(e.inputBuffer.getChannelData(0).slice());};
    source.connect(node);node.connect(silent);silent.connect(audio.destination);
    el("status").textContent="Listen for the tone.";await wait(280);tone(audio,760);await wait(145);
    capturing=true;el("status").textContent="Recording…";await wait(2600);capturing=false;
    if(ticket!==generation)return;
    tone(audio,460);await wait(130);
    const rate=audio.sampleRate;stop();
    const raw=Float32Array.from(data.flatMap(chunk=>Array.from(chunk)));
    const pcm=new Float32Array(Math.floor(raw.length*16000/rate));
    for(let i=0;i<pcm.length;i++){const start=Math.floor(i*rate/16000),end=Math.max(start+1,Math.floor((i+1)*rate/16000));let sum=0;for(let j=start;j<end;j++)sum+=raw[j];pcm[i]=sum/(end-start);}
    samples.push(features(pcm));el("reset").hidden=false;
    if(samples.length===4){
      el("record").hidden=true;profile=makeProfile(samples);el("save").hidden=false;el("phrase").textContent="Ready to save";
      el("status").textContent="The fresh “Hey Moto” matched, and “Hey Mona” stayed asleep. Tap Save calibration.";return;
    }
    const next=phrases[samples.length];el("phrase").textContent="Sample "+(samples.length+1)+" of 4 · "+next;el("record").textContent="Record “"+next+"”";
    el("status").textContent=samples.length===3?"For the comparison, say Hey Mona, with an N.":samples.length===2?"One more Hey Moto to check the first two.":"First example captured. Say Hey Moto again after the next tone.";
  }catch(e){el("status").textContent=e.name==="NotAllowedError"?"Microphone access is off. Allow the browser microphone and tap Record again.":e.message;}
  finally{stop();busy=false;el("record").disabled=false;el("reset").disabled=false;}
};
el("save").onclick=async()=>{
  if(!profile || busy)return;busy=true;el("save").disabled=true;el("reset").disabled=true;
  try{const r=await fetch("/wake-profile",{method:"POST",headers:{"Content-Type":"application/json"},body:JSON.stringify({profile,revision})});if(!r.ok)throw Error(r.status===400?"The saved profile changed. Reopen the recorder before replacing it.":r.status===403?"Pair this browser with DigiEye before saving.":"Couldn’t save. Your samples are still here; try again.");
    el("status").textContent=local?"Profile saved privately on the Mac.":"Profile saved for the paired Motorola. Open DigiEye on the updated phone to sync it.";el("save").hidden=true;samples=[];profile=null;
  }catch(e){el("status").textContent=e.message;}finally{busy=false;el("save").disabled=false;el("reset").disabled=false;}
};
