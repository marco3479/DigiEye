// Stage source and companion assets only. The local server also contains family data.
import {copyFileSync, mkdirSync, mkdtempSync, readFileSync, writeFileSync} from "node:fs";
import {join} from "node:path";
import {tmpdir} from "node:os";

const dir = mkdtempSync(join(tmpdir(),"digieye-cloud-"));
mkdirSync(join(dir,"api"));
mkdirSync(join(dir,"public"));
function copy(file, target = file) {
  copyFileSync(new URL(file,import.meta.url),join(dir,target));
}
for (const file of ["api/voice.mjs","api/archive.mjs","api/services.mjs","session-review.mjs","cloud-state.mjs","cloud-memo.mjs","cloud-script.mjs","phone-scripts.mjs","device.mjs","work.mjs","providers.mjs","gmail.mjs","cloud-http.mjs","cloud-history.mjs","conversation-history.mjs",
  "wake-profile.mjs","voice-request.mjs","voice-config.mjs","tools.mjs","provider-error.mjs","error-details.cjs","diagnostics.mjs","web-lookup.mjs","weather.mjs","review-reply.mjs"]) copy(file);
for (const asset of ["index.html","calibrate.html","calibrate.js","wake-features.mjs","app.js","style.css","worker.js","manifest.json"])
  copy("companion/"+asset,"public/"+(asset==="manifest.json" ? "manifest.webmanifest" : asset));
for (const asset of ["favicon","icon","icon-192","icon-512","icon-maskable"]) copy("../assets/"+asset+".png","public/"+asset+".png");
const lock = JSON.parse(readFileSync(new URL("package-lock.json",import.meta.url)));
const dependencies = Object.fromEntries(["@vercel/blob","web-push","html-to-text","quickjs-emscripten"].map(name=>[name,lock.packages["node_modules/"+name].version]));
writeFileSync(join(dir,"package.json"),JSON.stringify({name:"digieye",private:true,type:"module",dependencies}));
writeFileSync(join(dir,"vercel.json"),JSON.stringify({framework:null,outputDirectory:"public",
  functions:{"api/voice.mjs":{maxDuration:120},"api/archive.mjs":{maxDuration:60},"api/services.mjs":{maxDuration:180,includeFiles:"node_modules/@jitl/quickjs-wasmfile-release-sync/dist/*"}},
  rewrites:[...["google","gmail","x"].map(service=>({source:"/oauth/"+service,destination:"/api/services?op=oauth&service="+service})),...["history","pair","unpair","notifications","assistant-name","review-choice","retry-review","wake-profile","calibration-status"].map(op=>({source:"/"+op,destination:"/api/archive?op="+op}))],
  headers:[{source:"/(.*)",headers:[
    {key:"Cache-Control",value:"private, no-store"},{key:"Referrer-Policy",value:"no-referrer"},
    {key:"X-Content-Type-Options",value:"nosniff"},
    {key:"Content-Security-Policy",value:"default-src 'self'; frame-ancestors 'none'; object-src 'none'; base-uri 'none'"}]}]}));
writeFileSync(join(dir,"public","robots.txt"),"User-agent: *\nDisallow: /\n");
writeFileSync(join(dir,".vercelignore"),".env*\n.git*\nnode_modules\n");
console.log(dir);
