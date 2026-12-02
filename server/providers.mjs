import {recordError,upstreamError} from "./diagnostics.mjs";
import { origin } from "./device.mjs";
import { randomBytes, createHash } from "node:crypto";
import { readFile, writeFile, rename } from "node:fs/promises";
export function createProviders(storage, callbackOrigin = origin) {
  const callbacks = new Map();
  const refreshing = new Map();
  const provider = {
    google: {
      authorize: "https://accounts.google.com/o/oauth2/v2/auth", token: "https://oauth2.googleapis.com/token",
      scope: "https://www.googleapis.com/auth/drive.file",
    },
    gmail: {
      authorize:"https://accounts.google.com/o/oauth2/v2/auth", token:"https://oauth2.googleapis.com/token",
      scope:"https://www.googleapis.com/auth/gmail.readonly https://www.googleapis.com/auth/gmail.compose",
    },
    x: {
      authorize: "https://x.com/i/oauth2/authorize", token: "https://api.x.com/2/oauth2/token",
      scope: "tweet.read users.read offline.access",
    },
  };
  function config(service) {
    if (!Object.hasOwn(provider, service)) throw Error("Unknown provider.");
    const prefix = service === "gmail" ? "GOOGLE" : service.toUpperCase();
    const id = process.env["DIGIEYE_" + prefix + "_CLIENT_ID"];
    if (!id) throw Error("Configure the " + service + " OAuth client on the DigiEye backend first.");
    const secret = process.env["DIGIEYE_" + prefix + "_CLIENT_SECRET"];
    return { ...provider[service], id, secret, redirect: callbackOrigin + "/oauth/" + service };
  }
  function tokenFile(service) { return new URL(".env.oauth-" + service, import.meta.url); }
  async function exchange(service, fields) {
    const c = config(service);
    const headers = {};
    const form = new URLSearchParams({ ...fields, client_id: c.id });
    if (c.secret && service === "x") headers.Authorization = "Basic " + Buffer.from(c.id + ":" + c.secret).toString("base64");
    else if (c.secret) form.set("client_secret", c.secret);
    const r = await fetch(c.token, { method: "POST", headers, body: form, signal: AbortSignal.timeout(20000) });
    if (!r.ok) { await upstreamError("oauth.exchange",r); throw Error("Account authorization failed. Connect the account again."); }
    const token = await r.json();
    if (!token.access_token) throw Error("Provider did not issue access.");
    token.expires_at = Date.now() + (token.expires_in ?? 3600) * 1000;
    token.refresh_token ??= fields.refresh_token;
    if (storage) {await storage.write("oauth-"+service,token);return token.access_token;}
    const file = tokenFile(service);
    const temp = new URL(file + "." + randomBytes(6).toString("hex"));
    await writeFile(temp, JSON.stringify(token), { mode: 0o600 });
    await rename(temp, file);
    return token.access_token;
  }
  async function beginConnection(service) {
    const c = config(service);
    for (const [id, pending] of callbacks) if (pending.until < Date.now() || pending.service === service) callbacks.delete(id);
    const state = randomBytes(32).toString("base64url");
    const verifier = randomBytes(40).toString("base64url");
    const entry = {state,service,verifier,until:Date.now()+600000};
    if(storage) await storage.write("pending-"+service,entry); else callbacks.set(state,entry);
    const url = new URL(c.authorize);
    url.search = new URLSearchParams({ client_id: c.id, redirect_uri: c.redirect, response_type: "code", scope: c.scope,
      state, code_challenge_method: "S256", code_challenge: createHash("sha256").update(verifier).digest("base64url") }).toString();
    if (service !== "x") { url.searchParams.set("access_type", "offline"); url.searchParams.set("prompt", "consent"); }
    return { url: url.toString() };
  }
  async function completeConnection(url) {
    const state = url.searchParams.get("state");
    const service=url.pathname.split("/").pop();
    if (!Object.hasOwn(provider,service) || !state) throw Error("Invalid authorization.");
    const pending = storage ? await storage.consume("pending-"+service,state) : callbacks.get(state);
    callbacks.delete(state);
    if (!pending || url.pathname !== "/oauth/" + pending.service || pending.until < Date.now() || !url.searchParams.get("code")) throw Error("Authorization expired or declined.");
    await exchange(pending.service, { grant_type: "authorization_code", redirect_uri: config(pending.service).redirect,
      code: url.searchParams.get("code"), code_verifier: pending.verifier });
  }
  async function readToken(service) {
    return storage ? await storage.read("oauth-"+service) : JSON.parse(await readFile(tokenFile(service),"utf8"));
  }
  async function bearer(service) {
    config(service);
    let token;
    try { token = await readToken(service); }
    catch (error) {
      if (storage || error.code !== "ENOENT") throw error;
      throw Error("Connect "+service+" in Phone setup.");
    }
    if (!token) throw Error("Connect "+service+" in Phone setup.");
    if (Date.now() + 60000 < token.expires_at) return token.access_token;
    if (!token.refresh_token) throw Error("Reconnect " + service + ".");
    if (storage) return storage.lock("refresh-"+service,async()=>{
      const latest=await readToken(service);
      if (latest.expires_at>Date.now()+60000) return latest.access_token;
      return exchange(service,{grant_type:"refresh_token",refresh_token:latest.refresh_token});
    });
    if (!refreshing.has(service)) refreshing.set(service, exchange(service, { grant_type: "refresh_token", refresh_token: token.refresh_token }).finally(() => refreshing.delete(service)));
    return refreshing.get(service);
  }
  async function accountStatus(service) {
    try { config(service); } catch { return "OAuth client needed"; }
    try {
      const token=await readToken(service);
      if (!token) return "Account sign-in needed";
      return token.refresh_token || (token.access_token && token.expires_at>Date.now()) ? "Account linked" : "Reconnect account";
    } catch (error) {
      if (storage || error.code !== "ENOENT") throw error;
      return "Account sign-in needed";
    }
  }
  async function providerAction(action, args) {
    if (action === "status") return {gmail:await accountStatus("gmail"),x:await accountStatus("x"),google:await accountStatus("google")};
    const service = ["mentions","timeline"].includes(action) ? "x" : String(action).startsWith("gmail_") ? "gmail" : "google";
    const token = await bearer(service);
    async function api(url, payload, method = payload ? "POST" : "GET") {
      const response = await fetch(url, { method, headers: {
        Authorization: "Bearer " + token, "Content-Type": "application/json"
      }, body: payload ? JSON.stringify(payload) : undefined, signal: AbortSignal.timeout(20000) });
      if (!response.ok) { await upstreamError(service + ".request",response); throw Error(service + " returned " + response.status + "."); }
      return response.json();
    }
    if (service === "gmail") return (await import("./gmail.mjs")).gmailAction(action,args,api);
    if (service === "x") {
      const me = await api("https://api.x.com/2/users/me");
      const route = action === "mentions" ? "/mentions" : "/timelines/reverse_chronological";
      const params = new URLSearchParams({max_results:"5",expansions:"author_id","tweet.fields":"author_id"});
      if (args.page_token) params.set("pagination_token",args.page_token);
      const feed = await api("https://api.x.com/2/users/" + encodeURIComponent(me.data.id) + route + "?" + params);
      const authors = new Map((feed.includes?.users ?? []).map(u => [u.id, u.username]));
      const posts = (feed.data ?? []).map(post => ({ id: post.id, author: authors.get(post.author_id), text: post.text }));
      return action === "mentions" ? {mentions:posts} : {posts,next:feed.meta?.next_token};
    }
    if (action !== "export" || !args.title?.trim() || typeof args.text !== "string") throw Error("Invalid document.");
    const doc = await api("https://docs.googleapis.com/v1/documents", { title: args.title });
    if (args.text) {
      try { await api("https://docs.googleapis.com/v1/documents/" + encodeURIComponent(doc.documentId) + ":batchUpdate",
        { requests: [{ insertText: { location: { index: 1 }, text: args.text } }] }); }
      catch (error) { recordError("google.verify",error); return { result: "Google created " + args.title + ", but its contents could not be verified. Your local note is intact.", documentId: doc.documentId }; }
    }
    return { result: "Exported " + args.title + " to Google Docs.", documentId: doc.documentId };
  }

  return {beginConnection,completeConnection,providerAction};
}
export const {beginConnection,completeConnection,providerAction}=createProviders();
