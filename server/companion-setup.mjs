import {networkInterfaces} from "node:os";
import {execFileSync} from "node:child_process";
import {existsSync,mkdirSync,readFileSync,writeFileSync} from "node:fs";
import {fileURLToPath} from "node:url";
import {join} from "node:path";
import webpush from "web-push";

const address = process.argv[2];
const isLocal = Object.values(networkInterfaces()).flat().some(n=>n.family === "IPv4" && n.address === address);
if (!isLocal || !/^(10\.|192\.168\.|172\.(1[6-9]|2\d|3[01])\.)/.test(address)) throw Error("Pass this Mac's private Wi-Fi IPv4 address.");
const port=8743, origin="https://"+address+":"+port;
const dir=fileURLToPath(new URL("./.env-companion/",import.meta.url));
mkdirSync(dir,{recursive:true,mode:0o700});
process.umask(0o077);
const ssl=(...args)=>execFileSync("openssl",args,{cwd:dir,stdio:["ignore","ignore","pipe"]});
if (!existsSync(join(dir,"ca.key"))) ssl("req","-x509","-newkey","rsa:3072","-nodes","-days","3650","-sha256","-subj","/CN=DigiEye Home Companion CA","-addext","basicConstraints=critical,CA:TRUE,pathlen:0","-addext","keyUsage=critical,keyCertSign,cRLSign","-keyout","ca.key","-out","ca.crt");
const path=join(dir,"network.json");
const previous=existsSync(path) ? JSON.parse(readFileSync(path,"utf8")) : {};
// Retain a valid hostname-matched leaf: administrators may trust this exact certificate.
let renew = true;
if (previous.host === address && existsSync(join(dir,"host.key"))) {
  try {
    ssl("verify","-CAfile","ca.crt","-verify_ip",address,"host.crt");
    ssl("x509","-checkend","604800","-noout","-in","host.crt");
    renew = false;
  } catch { /* Renew an invalid or expiring certificate. */ }
}
if (renew) {
  ssl("req","-new","-newkey","rsa:2048","-nodes","-subj","/CN=DigiEye Home Companion","-out","host.csr","-keyout","host.key");
  writeFileSync(join(dir,"host.ext"),"basicConstraints=CA:FALSE\nkeyUsage=digitalSignature,keyEncipherment\nextendedKeyUsage=serverAuth\nsubjectAltName=IP:"+address+"\n");
  ssl("x509","-req","-in","host.csr","-CA","ca.crt","-CAkey","ca.key","-CAcreateserial","-out","host.crt","-days","180","-sha256","-extfile","host.ext");
}
writeFileSync(path,JSON.stringify({origin,host:address,port,vapid:previous.vapid ?? webpush.generateVAPIDKeys()}),{mode:0o600});
console.log("Companion address: "+origin+"\nPublic home-network certificate: "+join(dir,"ca.crt"));
