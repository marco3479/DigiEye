const el = id => document.getElementById(id);
const post = async (path,input) => {
  const response = await fetch(path,{method:"POST",headers:{"Content-Type":"application/json"},body:JSON.stringify(input)});
  const result = await response.json();
  if (!response.ok) throw Error(result.error);
  return result;
};
let key, macOrigin, loading = false, reviews = false;
let calibrationRevision=0;
el("remove-calibration").onclick=async()=>{
  if (!confirm("Remove the saved Hey Moto pronunciation profile from the paired phone on its next sync?"))return;
  try {await post("/wake-profile",{profile:null,revision:calibrationRevision});await refresh();}
  catch(e){el("notice").textContent=e.message;}
};
let shownName, editingName=false;
function showName(setting) {
  if (!setting) return;
  if (!editingName && shownName!==setting.name) {el("assistant-name").value=setting.name;shownName=setting.name;}
  el("name-state").textContent=setting.error || (setting.name===setting.active ?
    "Say “Hey "+setting.active+"” to start and “Bye "+setting.active+"” to finish." :
    "Waiting for the phone to apply "+setting.name+".");
}
el("assistant-name").oninput=()=>{editingName=true;};
el("name-form").onsubmit=async event=>{
  event.preventDefault();
  try {const state=await post("/assistant-name",{name:el("assistant-name").value});editingName=false;shownName=undefined;showName(state);}
  catch(error){el("name-state").textContent=error.message;}
};
let workerSetup;
function prepareNotifications() {
  if (!workerSetup) workerSetup = navigator.serviceWorker.register("/worker.js")
    .then(()=>navigator.serviceWorker.ready).catch(error=>{
      workerSetup = undefined;
      if (/ssl|certificat|securityerror/i.test(String(error))) throw Error("This browser does not trust the companion certificate for background notifications. Trust the certificate on this device, reopen the browser and retry.");
      throw error;
    });
  return workerSetup;
}
let sessions = [];
let selection;
let navVersion, threadVersion;
const dayFormat = new Intl.DateTimeFormat(undefined,{month:"long",day:"numeric",year:"numeric"});
const timeFormat = new Intl.DateTimeFormat(undefined,{hour:"numeric",minute:"2-digit"});
function element(tag, text, className) {
  const node=document.createElement(tag);
  if (text !== undefined) node.textContent=text;
  if (className) node.className=className;
  return node;
}
function titleFor(session) {
  const utterances=session.lines.filter(l=>l.role==="You").map(l=>l.text.trim().replace(/\s+/g," ")).filter(Boolean);
  const first=utterances.find(t=>! /^(?:(?:hey|hi|bye)[ ,]+digi|confirm action|cancel action)[.!?]*$/i.test(t)) || utterances[0];
  return first ? (first.length>80 ? first.slice(0,77).trimEnd()+"…" : first) : "Voice conversation";
}
function choose(id) {
  if (!sessions.some(session=>session.id===id)) return;
  selection=id;
  render(sessions);
}
el("picker").onchange=event=>choose(event.target.value);
el("list").onclick=event=>{
  const button=event.target.closest("button[data-session]");
  if (button) choose(button.dataset.session);
};
function textWithSources(text) {
  const p=element("p");
  if (!text.startsWith("Web sources (")) {p.textContent=text;return p;}
  for (const piece of text.split(/(https?:\/\/[^\s]+)/)) {
    try {
      const url=new URL(piece);
      if (url.protocol==="https:" || url.protocol==="http:") {
        const a=element("a",url.hostname); a.href=url.href;a.target="_blank";a.rel="noopener noreferrer";p.append(a);continue;
      }
    } catch { /* Plain text between source links. */ }
    p.append(piece);
  }
  return p;
}
function reviewPanel(session) {
  const box=element("details",undefined,"receipt");
  const review=session.review;
  box.append(element("summary",review?.status==="ready" ? "Conversation review · "+(review.score==null?"Unscored":review.score+"/5") : "Conversation review"));
  const feedback=element("p","");
  feedback.setAttribute("role","status");
  function action(text,fn) {
    const b=element("button",text);b.type="button";
    b.onclick=async()=>{b.disabled=true;try {await fn();} catch {feedback.textContent="Could not complete that action. Try again.";} finally {b.disabled=false;}};
    return b;
  }
  if(review?.status!=="ready"){
    box.append(element("p",review?.status==="pending"?"Review in progress.":"A review is available on request."),
      action("Run review",async()=>{await post("/retry-review",{id:session.id});await refresh();}),feedback);
    return box;
  }
  box.append(element("p",review.outcome));
  for(const observation of review.observations)box.append(element("p",observation));
  review.suggestions.forEach((item,index)=>{
    const group=element("section");group.append(element("h3",item.change),element("p",item.evidence),element("p","Acceptance test · "+item.test));
    const choose=async choice=>{await post("/review-choice",{id:session.id,index,choice});await refresh();};
    if(item.decision==="approved")group.append(element("strong","Approved for development"),action("Copy brief for Codex",async()=>{
      await navigator.clipboard.writeText(item.change+"\n\nEvidence: "+item.evidence+"\nAcceptance test: "+item.test);
      feedback.textContent="Approved brief copied."; }),action("Undo approval",()=>choose("pending")));
    else if(item.decision==="dismissed")group.append(element("p","Dismissed"),action("Reconsider",()=>choose("pending")));
    else group.append(action("Approve for development",()=>choose("approved")),action("Dismiss",()=>choose("dismissed")));
    box.append(group);
  });
  box.append(feedback);return box;
}
function render(next) {
  sessions=next;
  const session=sessions.find(s=>s.id===selection) || sessions[0];
  const switched=session?.id !== el("reader").dataset.session;
  selection=session?.id;
  const nav=sessions.map(s=>[s.id,titleFor(s),s.started,s.ended]);
  const navKey=JSON.stringify(nav);
  if (navVersion!==navKey) {
    const focused=document.activeElement?.dataset.session;
    el("list").replaceChildren();el("picker").replaceChildren();
    let currentDay;
    for (const [id,title,started,ended] of nav) {
      const day=dayFormat.format(started),time=timeFormat.format(started);
      if (day!==currentDay) {el("list").append(element("p",day,"day"));currentDay=day;}
      const button=element("button",undefined,"thread-link");button.dataset.session=id;
      button.append(element("strong",title),element("small",time+(ended?"":" · In progress")));el("list").append(button);
      const option=element("option",day+" · "+time+" · "+title);option.value=id;el("picker").append(option);
      if(focused===id)button.focus({preventScroll:true});
    }
    navVersion=navKey;
  }
  for (const button of el("list").querySelectorAll("button")) button.setAttribute("aria-current",String(button.dataset.session===selection));
  el("picker").disabled=!session;el("picker").value=selection || "";
  const version=JSON.stringify(session) ?? "";
  if(threadVersion===version && !switched)return;
  threadVersion=version;
  const reader=el("reader"),messages=el("messages");
  const nearEnd=reader.scrollHeight-reader.scrollTop-reader.clientHeight<64;
  const offset=reader.scrollTop;
  const expanded=new Set([...messages.querySelectorAll("details[open]")].map(node=>node.dataset.index));
  const focusedReceipt=document.activeElement?.closest("details.receipt")?.dataset.index;
  messages.replaceChildren();el("session-meta").replaceChildren();
  reader.dataset.session=selection || "";
  el("thread-title").textContent=session ? titleFor(session) : "Conversation history";
  if(!session){messages.append(element("p","Shared conversations will appear here after the next voice session.","empty"));return;}
  el("session-meta").append(element("span",dayFormat.format(session.started)+" · "+timeFormat.format(session.started)));
  if (!session.ended) el("session-meta").append(element("span","In progress","live"));
  if(session.ended && reviews){
    const panel=reviewPanel(session);panel.dataset.index="review";panel.open=!switched && expanded.has("review");messages.append(panel);
  }
  const errors=session.lines.filter(line=>line.role==="Phone" && line.text.startsWith("Error detail · "));
  if (errors.length) {
    const panel=element("details",undefined,"receipt");panel.dataset.index="errors";
    panel.open=!switched && expanded.has("errors");
    panel.append(element("summary","Error details ("+errors.length+")"));
    for (const line of errors) {
      const entry=element("p");
      if (Number.isFinite(line.at)) entry.append(element("b",new Date(line.at).toLocaleTimeString()+" · "));
      entry.append(document.createTextNode(line.text.slice("Error detail · ".length)));panel.append(entry);
    }
    messages.append(panel);
    if (!switched && focusedReceipt==="errors") panel.firstChild.focus({preventScroll:true});
  }
  let group;
  for (const [index,line] of session.lines.entries()) {
    const text=line.text.trim();
    if(!text || (line.role==="Phone" && text.startsWith("Error detail · ")))continue;
    if(line.role==="Phone") {
      if (!group) {
        group=element("details",undefined,"receipt");group.dataset.index=String(index);
        group.open=!switched && expanded.has(String(index));
        group.append(element("summary","Phone activity"));messages.append(group);
        if(!switched && focusedReceipt===String(index))group.firstChild.focus({preventScroll:true});
      }
      group.append(textWithSources(text));continue;
    }
    group=undefined;
    const isUser=line.role==="You",article=element("article",undefined,"turn "+(isUser?"user":"agent"));
    const label=element("div",undefined,"byline");label.append(element("b",isUser?"Phone user":"DigiEye"));
    if(Number.isFinite(line.at))label.append(element("time",timeFormat.format(line.at)));
    article.append(label,element("p",text));messages.append(article);
  }
  if (!messages.childElementCount) messages.append(element("p",session.ended?"No speech was transcribed in this session.":"Waiting for the first turn…","empty"));
  if(switched)reader.scrollTop=0;
  else reader.scrollTop=nearEnd && !session.ended ? reader.scrollHeight : offset;
}
let nextRefresh = 0;
async function refresh() {
  if (loading) return;
  loading=true;
  try {
    const response=await fetch("/history",{cache:"no-store"});
    if (response.status===403) {
      el("paired").hidden=true; el("pair").hidden=false; el("settings").hidden=true;render([]);selection=undefined; return;
    }
    if(response.status===503) {
      nextRefresh=Date.now()+60000;
      el("status").textContent="Conversation history is temporarily unavailable on DigiEye’s server. This page will retry in a minute.";
      return;
    }
    if(!response.ok) throw Error();
    const data=await response.json();
    if(data.calibration){
      const w=data.calibration;calibrationRevision=w.revision;el("remove-calibration").hidden=!w.configured;
      el("calibration-state").textContent=w.applied!==w.revision ? "Waiting for the updated phone to sync." : w.configured ? "Calibration applied on Moto." : "";
    }
    reviews=data.reviews===true; showName(data.assistant); key=data.key; macOrigin=data.macOrigin; el("mac").hidden=!macOrigin;
    if (el("paired").hidden && "serviceWorker" in navigator) {
      void prepareNotifications().then(async registration=>{
        const subscribed=await registration.pushManager?.getSubscription();
        el("notice").textContent=subscribed ? "Notifications enabled." : "Background notification service ready.";
      }).catch(error=>{el("notice").textContent=error.message;});
    }
    el("paired").hidden=false; el("settings").hidden=false; el("pair").hidden=true; el("status").textContent=""; render(data.sessions);
    nextRefresh=Date.now()+(data.sessions.some(session=>!session.ended) ? 10000 : 60000);
  } catch { el("status").textContent="Connection lost. Check your internet connection and try again."; }
  finally {loading=false;}
}
el("pair").onsubmit=async event=>{
  event.preventDefault();
  try {await post("/pair",{code:el("code").value}); el("code").value=""; await refresh();}
  catch(error){el("status").textContent=error.message;}
};
el("disconnect").onclick=async()=>{
  try {await post("/unpair",{}); await refresh(); el("notice").textContent="";}
  catch(error){el("status").textContent=error.message;}
};
el("mac").onclick=()=>{if(macOrigin) location.assign(macOrigin);};
el("notifications").onclick=async()=>{
  try {
    if (!("serviceWorker" in navigator) || !("PushManager" in window) || !("Notification" in window))
      throw Error("For background alerts, open this as a Home Screen app in a browser that supports Web Push. The open page refreshes automatically.");
    el("notice").textContent="Waiting for notification permission. Check the browser’s permission prompt.";
    if(await Notification.requestPermission()!=="granted") throw Error("Enable notifications in your browser settings to receive alerts.");
    const registration=await prepareNotifications();
    el("notice").textContent="Connecting this browser to its push service…";
    const bytes=Uint8Array.from(atob(key.replace(/-/g,"+").replace(/_/g,"/")),c=>c.charCodeAt(0));
    const subscription=await registration.pushManager.getSubscription() || await registration.pushManager.subscribe({userVisibleOnly:true,applicationServerKey:bytes});
    await post("/notifications",subscription); el("notice").textContent="Notifications enabled for completed conversations.";
  } catch(error){el("notice").textContent=error.message;}
};
void refresh(); setInterval(()=>{if(!document.hidden && Date.now()>=nextRefresh) void refresh();},3000);
document.addEventListener("visibilitychange",()=>{if(!document.hidden) void refresh();});
