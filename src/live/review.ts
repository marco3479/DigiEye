export type RequestReview = (title: string, detail: string, spokenDetail?: string, scope?: ReviewScope) => Promise<boolean>;
const digits = ["zero","one","two","three","four","five","six","seven","eight","nine"];

export function spokenNumber(number: string): string {
  const raw = number.replace(/[^0-9]/g, "");
  // Pause at familiar dialing groups so a listener can distinguish a repeated digit.
  const groups = raw.length === 10 ? [raw.slice(0,3), raw.slice(3,6), raw.slice(6)] :
    raw.length === 11 && raw.startsWith("1") ? [raw[0], raw.slice(1,4), raw.slice(4,7), raw.slice(7)] :
      raw.match(/.{1,3}/g) ?? [];
  return (number.startsWith("+") ? "plus " : "") + groups.map(group => [...group].map(d => digits[Number(d)]).join(" ")).join(", ");
}

// Consecutive tool calls can have different IDs even when the model is retrying
// the same cancelled action. Only a new human request can reopen action review.
export class ReviewGate {
  waiting = false;
  cancelled() { this.waiting = true; }
  userInput(text: string) {
    const phrase = text.toLowerCase().replace(/[.,!?]/g, "").trim();
    if (this.waiting && phrase.split(/\s+/).length >= 2 &&
        !/^(?:please )?(?:confirm|cancel|do not|don't|no\b|yes\b|never mind)/.test(phrase)) this.waiting = false;
  }
}

export type Review = { title: string; detail: string; spokenDetail?: string; scope?: ReviewScope; finish: (approved: boolean) => void };

export function endsHandsFree(text: string): boolean {
  const words = text.toLowerCase().replace(/[.,!?]/g, "").replace(/[-\s]+/g, " ").trim();
  return /^(?:please )?(?:microphone off|stop listening|(?:turn|switch) off (?:the |my )?(?:microphone|hands free)|(?:disable|stop) hands free)(?: now)?(?: please)?$/.test(words);
}

export function endsVoice(text: string, name="Digi"): boolean {
  const fold=(value:string)=>value.normalize("NFD").replace(/[\u0300-\u036f]/g,"").toLowerCase();
  const phrase=fold(text).replace(/[^a-z0-9\p{L}]+/gu," ").trim().replace(/\s+/g," ");
  const address=fold(name);
  const aliases=address==="digi" ? ["digi","diggy","diggie","digit","dg","d g","did gee"] :
    address==="moto" ? ["moto","motto","mo toe","mow toe"] : [address];
  const farewell=phrase.replace(/^(?:(?:all right|alright|okay|ok|thanks|thank you|then|well|gracias|bueno) )+/,"")
    .replace(/ (?:please|thanks|thank you|gracias)$/,"");
  if (["bye","bye bye","goodbye","adios","hasta luego","chao","chau"].includes(farewell)) return true;
  if (aliases.some(alias=>["bye","by","buy","goodbye","bye bye","adios","hasta luego","chao","chau"]
    .some(word=>farewell===word+" "+alias || farewell===word+alias))) return true;
  if (["microphone off","stop listening","and the voice session now"].includes(phrase)) return true;
  return /^(?:please )?(?:end|close|stop) (?:the |this |my )?(?:voice |live )?session(?: now)?(?: please)?$/.test(phrase);
}

export type ReviewScope = "contact edits" | "file moves" | "draft edits" | "sound picker changes" | "Home edits" | "cloud coding steps";
function normalizedAnswer(text:string) {
  return text.toLowerCase().normalize("NFD").replace(/[\u0300-\u036f]/g,"")
    .replace(/[.,!¡¿]/g," ").replace(/\s+/g," ").trim();
}

// Only an answer from the caller to the currently pending proposal releases an action.
// Questions, qualifiers and new requests stay in the conversation.
export function reviewAnswer(text: string): boolean | undefined {
  const phrase = normalizedAnswer(text);
  if (phrase === "just this one" || phrase === "solo esta vez") return true;
  if (phrase.includes("?") || phrase==="por favor") return;
  if (/^(?:no|no gracias|no thanks|cancel(?: action| it)?|cancelalo|cancela(?: eso)?|mejor no|espera|wait|stop|never mind|not now|ahora no)$/.test(phrase) ||
      /^(change |instead |do not |don't |no[, ]|mejor cambia )/.test(phrase)) return false;
  if (/^(?:(?:yes|yeah|yep|okay|ok|sure|absolutely|go for it|please do|go ahead|do it|sounds good|that.s right|confirm action|si|dale|adelante|claro|hazlo|hagalo|hacelo|procede|proceda|autorizado|por favor|es correcto|de acuerdo|esta bien)(?: |$))+$/.test(phrase)) return true;
}

export function approveGroup(text:string) {
  if (/^(?:(?:yes|yeah|okay|ok|si|dale) )?(?:go ahead with the rest|approve the rest|allow the rest|all of them|all of those|do the rest|for the rest of this session|todos estos|haz el resto|si a todo)$/.test(normalizedAnswer(text))) return true;
  return /^(?:(?:yes|si|okay|ok|dale) )?(?:(?:yes to all|allow (?:the rest|these changes|all of these))(?: for this (?:conversation|session))?|(?:permite|permita|autoriza|aprueba) (?:el resto|estos cambios|todos estos cambios)(?: por esta (?:sesion|conversacion))?)$/.test(normalizedAnswer(text));
}

export function routeCommand(text: string): "earpiece"|"speaker"|undefined {
  const phrase = text.toLowerCase().replace(/[.,!?]/g,"").replace(/\s+/g," ").trim();
  const match = /^(?:(?:can|could|would) you |please )?(?:switch(?: me)? to|put me (?:back )?on|use|turn on) (?:the |my )?(earpiece|speakerphone|speaker)(?: please)?$/.exec(phrase);
  if (match) return match[1] === "earpiece" ? "earpiece" : "speaker";
}


// Only complete recording commands take this shortcut. Open-ended requests stay with the voice agent.
function addressedCommand(text:string,name:string) {
  const phrase=text.toLowerCase().replace(/[.,!?¡¿]/g," ").replace(/\s+/g," ").trim();
  for (const greeting of ["hey","oye"]) {
    const prefix=greeting+" "+name.toLowerCase()+" ";
    if (phrase.startsWith(prefix)) return phrase.slice(prefix.length);
  }
  return phrase;
}

export function memoCommand(text:string,name="Digi"): {action:"record", duration_seconds?:number} | undefined {
  const phrase=addressedCommand(text,name).replace(/[-\s]+/g," ");
  const match = /^(?:(?:ah|uh|um|hey digi|okay|please|can you|could you|would you|i want you to|i would like you to|i[’']d like you to) )*(?:record|(?:start|begin) recording|(?:start|begin|make) a recording|(?:start|record) (?:a |an )?(?:voice |audio )?memo)(?: for me)?(?: for ([a-z0-9 ]+) (seconds?|minutes?))?(?: please)?$/.exec(phrase);
  if (/^(?:(?:oye digi|por favor) )?(?:graba|empieza a grabar|inicia la grabación|empieza la grabación|graba una nota de voz)(?: por favor)?$/.test(phrase)) return {action:"record"};
  if (!match) return;
  if (!match[1]) return {action:"record"};
  const words = match[1].split(" ");
  const small = ["zero","one","two","three","four","five","six","seven","eight","nine","ten","eleven","twelve","thirteen","fourteen","fifteen","sixteen","seventeen","eighteen","nineteen"];
  const tens = ["twenty","thirty","forty","fifty","sixty"];
  let value = Number(match[1]);
  if (!Number.isInteger(value)) {
    if (words.length===1 && words[0]==="a") value=1;
    else if (words.length===1 && small.includes(words[0])) value=small.indexOf(words[0]);
    else if (tens.includes(words[0]) && (words.length===1 || (words.length===2 && small.indexOf(words[1])>=1 && small.indexOf(words[1])<=9))) {
      value=(2+tens.indexOf(words[0]))*10 + (words.length===2 ? small.indexOf(words[1]) : 0);
    } else return;
  }
  const seconds = value * (match[2].startsWith("minute") ? 60 : 1);
  if (seconds>=5 && seconds<=3600) return {action:"record",duration_seconds:seconds};
}

export function requestsMemoPlayback(text: string,name="Digi"): boolean {
  const phrase=addressedCommand(text,name);
  return /^(?:(?:okay|please|hey digi|can you|could you|i want you to) )*play (?:back (?:the |my |that )?(?:last |latest )?(?:recording|memo)|(?:the |my |that )?(?:last |latest )?(?:recording|memo)(?: back)?|it back)(?: (?:to|for) me)?(?: please)?$/.test(phrase);
}
