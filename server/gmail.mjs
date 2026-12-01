import {convert} from "html-to-text";
const root = "https://gmail.googleapis.com/gmail/v1/users/me";
const selectHeader = (msg,name) => msg.payload?.headers?.find(h=>h.name.toLowerCase()===name.toLowerCase())?.value ?? "";
function messageDetails(msg) {
  return {id:msg.id,from:selectHeader(msg,"from"),to:selectHeader(msg,"to"),subject:selectHeader(msg,"subject"),snippet:msg.snippet};
}
function plainText(part) {
  if (!part || part.filename) return "";
  if (["text/plain","text/html"].includes(part.mimeType) && part.body?.data) {
    const bytes=Buffer.from(part.body.data,"base64url");
    const contentType=selectHeader({payload:part},"content-type");
    const charset=/charset=["']?([^"';\s]+)/i.exec(contentType)?.[1] || "utf-8";
    let text;
    try { text=new TextDecoder(charset).decode(bytes); } catch { text=bytes.toString("utf8"); }
    if (part.mimeType==="text/plain") return text;
    return convert(text,{wordwrap:false,selectors:[{selector:"a",options:{ignoreHref:true}},{selector:"img",format:"skip"}]});
  }
  const parts=part.parts ?? [];
  if (part.mimeType==="multipart/alternative") {
    for (const choice of [...parts.filter(p=>p.mimeType==="text/plain"),...parts.filter(p=>p.mimeType!=="text/plain")]) {
      const text=plainText(choice);
      if (text.trim()) return text;
    }
    return "";
  }
  return parts.map(plainText).filter(Boolean).join("\n");
}
function idPath(id) {
  if (typeof id!=="string" || !/^[a-zA-Z0-9_-]{1,180}$/.test(id)) throw Error("Choose a returned message or draft ID.");
  return encodeURIComponent(id);
}
export async function gmailAction(action,a,api) {
  if (action === "gmail_list") {
    const params=new URLSearchParams({q:a.query || "in:inbox",maxResults:"5"});
    if (a.page_token) params.set("pageToken",a.page_token);
    const page=await api(root+"/messages?"+params);
    const messages=await Promise.all((page.messages ?? []).map(async m=>messageDetails(await api(root+"/messages/"+idPath(m.id)+"?format=metadata&metadataHeaders=From&metadataHeaders=To&metadataHeaders=Subject"))));
    return {messages,next:page.nextPageToken};
  }
  if (action === "gmail_drafts") {
    const params=new URLSearchParams({maxResults:"5"});
    if (a.page_token) params.set("pageToken",a.page_token);
    const page=await api(root+"/drafts?"+params);
    const drafts=await Promise.all((page.drafts ?? []).map(async entry=>{
      const current=await api(root+"/drafts/"+idPath(entry.id)+"?format=metadata");
      return {...messageDetails(current.message),draftId:entry.id};
    }));
    return {drafts,next:page.nextPageToken};
  }
  const draft=action==="gmail_read_draft" || action==="gmail_edit_draft";
  let existing;
  if (draft || action==="gmail_read") {
    const reply=await api(root+(draft?"/drafts/":"/messages/")+idPath(a.id)+"?format=full");
    existing=draft ? reply.message : reply;
    if (action!=="gmail_edit_draft") {
      const body=plainText(existing.payload);
      const page=a.page ?? 1;
      if (!Number.isInteger(page) || page<1 || page>10000) throw Error("Choose a valid message page.");
      const text=body || existing.snippet || "";
      return {...messageDetails(existing),draftId:draft?a.id:undefined,body:text.slice((page-1)*4000,page*4000),
        nextPage:text.length>page*4000 ? page+1 : undefined,excerptOnly:!body};
    }
    if (a.expected_message_id !== existing.id) throw Error("Read the current draft before editing; its contents may have changed.");
    if (selectHeader(existing,"X-DigiEye-Draft")!=="1") throw Error("Edit this existing draft in the Gmail app to preserve its original formatting and headers.");
    if (existing.payload?.mimeType!=="text/plain" || existing.payload?.parts?.length ||
        ["cc","bcc","references","in-reply-to","reply-to"].some(h=>selectHeader(existing,h))) {
      throw Error("Open this draft in Gmail to preserve attachments, recipients and reply details.");
    }
  }
  if (action!=="gmail_draft" && action!=="gmail_edit_draft") throw Error("Unknown Gmail action.");
  const to=a.to ?? (existing && selectHeader(existing,"to")) ?? "";
  const subject=a.subject ?? (existing && selectHeader(existing,"subject")) ?? "";
  const body=a.body ?? (existing && plainText(existing.payload));
  if (typeof to!=="string" || typeof subject!=="string" || /[\r\n]/.test(to+subject) ||
      typeof body!=="string" || !body.trim() || body.length>80000 || subject.length>300 || to.length>500) throw Error("Give the draft text and a single-line recipient and subject.");
  const raw=Buffer.from(["To: "+to,"Subject: =?UTF-8?B?"+Buffer.from(subject).toString("base64")+"?=","MIME-Version: 1.0","X-DigiEye-Draft: 1",
    "Content-Type: text/plain; charset=UTF-8","Content-Transfer-Encoding: base64","",Buffer.from(body).toString("base64").match(/.{1,76}/g).join("\r\n")].join("\r\n")).toString("base64url");
  const result=await api(root+"/drafts"+(existing?"/"+idPath(a.id):""),{message:{raw,...(existing?.threadId?{threadId:existing.threadId}:{})}},existing?"PUT":"POST");
  return {draftId:result.id,result:"Draft saved in Gmail. It is unsent."};
}
