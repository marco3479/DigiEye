import https from "node:https";
import http from "node:http";
import {readFileSync,existsSync} from "node:fs";
import {fileURLToPath} from "node:url";
import {join} from "node:path";
import webpush from "web-push";
import {ConversationHistory} from "./conversation-history.mjs";

export function openHistory(phoneRequest) {
  const directory = fileURLToPath(new URL("./.env-companion/",import.meta.url));
  const configPath = join(directory,"network.json");
  const loopback = process.env.DIGIEYE_COMPANION === "loopback";
  const enabled = (loopback || process.env.DIGIEYE_COMPANION === "1") && existsSync(configPath);
  const config = enabled ? JSON.parse(readFileSync(configPath)) : {};
  const macOrigin = enabled ? "http://127.0.0.1:"+(config.port+1) : "";
  const cookieName = loopback ? "digieye_dev_"+(config.port+1) : "digieye";
  const history = new ConversationHistory(directory,loopback ? macOrigin : config.origin, sub => {
    if (!enabled || !sub) return;
    void webpush.sendNotification(sub,JSON.stringify({title:"DigiEye",body:"A shared conversation is ready to review."}),{
      TTL:3600, timeout:6000, vapidDetails:{subject:"mailto:admin@digieye.local",...config.vapid}
    }).catch(error => {
      if ([404,410].includes(error.statusCode) && history.state.subscription?.endpoint === sub.endpoint) {
        delete history.state.subscription; history.save();
      }
    });
  });
  if (!enabled) return history;
  const assets = new Map(Object.entries({
    "/": ["./companion/index.html", "text/html"],
    "/calibrate.html": ["./companion/calibrate.html","text/html"],
    "/calibrate.js": ["./companion/calibrate.js","text/javascript"],
    "/wake-features.mjs": ["./companion/wake-features.mjs","text/javascript"],
    "/app.js": ["./companion/app.js", "text/javascript"],
    "/style.css": ["./companion/style.css", "text/css"],
    "/worker.js": ["./companion/worker.js", "text/javascript"],
    "/manifest.webmanifest": ["./companion/manifest.json", "application/manifest+json"],
    "/favicon.png": ["../assets/favicon.png", "image/png"],
    "/icon.png": ["../assets/icon.png", "image/png"],
    "/icon-192.png": ["../assets/icon-192.png", "image/png"],
    "/icon-512.png": ["../assets/icon-512.png", "image/png"],
    "/icon-maskable.png": ["../assets/icon-maskable.png", "image/png"],
  }).map(([path, [file, type]]) => [path, {type, data: readFileSync(new URL(file, import.meta.url))}]));
  const handle = (origin) => async(req,res) => {
    res.setHeader("Cache-Control","no-store"); res.setHeader("X-Content-Type-Options","nosniff");
    res.setHeader("Referrer-Policy","no-referrer");
    res.setHeader("Content-Security-Policy","default-src 'self'; frame-ancestors 'none'; object-src 'none'; base-uri 'none'");
    function json(status,data) {res.writeHead(status,{"Content-Type":"application/json"});res.end(JSON.stringify(data));}
    if (req.headers.host !== new URL(origin).host) return json(403,{error:"Wrong host"});
    if (phoneRequest && origin === config.origin && req.method === "POST" && /^\/phone\/[a-z-]+$/.test(req.url)) {
      req.url = req.url.slice("/phone".length);
      return phoneRequest(req, res);
    }
    const asset = assets.get(req.url);
    if (asset && req.method === "GET") {res.writeHead(200,{"Content-Type":asset.type}); return res.end(asset.data);}
    const cookie = (req.headers.cookie ?? "").split(";").map(part=>part.trim()).find(part=>part.startsWith(cookieName+"="))?.slice(cookieName.length+1);
    const paired = history.authorized(cookie) || (origin===macOrigin && history.authorizedMac(cookie));
    if (req.method === "GET" && req.url === "/history" && paired) {
      return json(200,{sessions:history.sessions(true),assistant:history.assistantName(),calibration:history.calibrationStatus(),key:config.vapid.publicKey,macOrigin:origin===config.origin && req.socket.remoteAddress===config.host ? macOrigin : null});
    }
    if (req.method !== "POST" || req.headers.origin !== origin) return json(403,{error:"Pair this browser first."});
    try {
      let raw = "";
      for await (const chunk of req) { raw += chunk; if (raw.length > (req.url==="/wake-profile" ? 24000 : 8192)) return json(413,{}); }
      const input = JSON.parse(raw);
      if (req.url === "/pair") {
        const secret = (origin===macOrigin && history.redeemMac(String(input.code))) || history.redeem(String(input.code));
        if (!secret) return json(403,{error:"Invalid or expired code. Request another on the phone running DigiEye."});
        res.setHeader("Set-Cookie",cookieName+"="+secret+"; Secure; HttpOnly; SameSite=Strict; Path=/; Max-Age=2592000");
        return json(200,{ok:true});
      }
      if (req.url === "/calibration-status" && paired) return json(200,history.calibrationStatus());
      if (req.url === "/wake-profile" && paired) return json(200,history.setWakeProfile(input.profile,input.revision));
      if (req.url === "/assistant-name" && paired) {
        try {return json(200,history.setAssistantName(input.name));}
        catch(error) {return json(400,{error:error.message});}
      }
      if (req.url === "/notifications" && paired) {history.subscribe(input); return json(200,{ok:true});}
      if (req.url === "/unpair" && paired) {history.phone({action:"revoke"}); return json(200,{ok:true});}
      return json(403,{error:"Pair this browser first."});
    } catch {return json(400,{error:"Could not complete request."});}
  };
  const local=http.createServer(handle(macOrigin));
  local.on("error",error=>console.error("Mac companion unavailable:",error.code));
  local.listen(config.port+1,"127.0.0.1");
  if (loopback) return history;
  const server=https.createServer({key:readFileSync(join(directory,"host.key")),
    cert:Buffer.concat([readFileSync(join(directory,"host.crt")),existsSync(join(directory,"ca.crt")) ? readFileSync(join(directory,"ca.crt")) : Buffer.alloc(0)])},handle(config.origin));
  server.on("error", error => { history.origin = ""; console.error("Companion listener unavailable:",error.code); });
  server.listen(config.port,config.host,() => console.log("Home-network companion listening at "+config.origin));
  return history;
}
