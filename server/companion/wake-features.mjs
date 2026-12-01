// Quantized, per-frame spectral shape at fixed frequencies (16 kHz mono).
const centers=[250,360,500,680,880,1120,1400,1750,2150,2600,3150,3700];
const coefficients=centers.map(f=>2*Math.cos(2*Math.PI*f/16000));
const window=Array.from({length:400},(_,i)=>0.5-0.5*Math.cos(2*Math.PI*i/399));
export function features(pcm) {
  const frames=[], power=[];
  for(let at=0;at+400<=pcm.length;at+=320) {
    let energy=0;
    const frame=window.map((w,i)=>{const x=pcm[at+i];energy+=x*x;return x*w;});
    power.push(energy/400);
    const bands=coefficients.map(c=>{
      let a=0,b=0;
      for(const x of frame){const next=x+c*a-b;b=a;a=next;}
      return Math.log(1e-10+Math.max(0,a*a+b*b-c*a*b));
    });
    const mean=bands.reduce((a,b)=>a+b,0)/bands.length;
    const norm=Math.sqrt(bands.reduce((a,b)=>a+(b-mean)**2,0))||1;
    frames.push(bands.map(x=>Math.round(100*(x-mean)/norm)));
  }
  const sorted=power.slice().sort((a,b)=>a-b);
  const peak=sorted.at(-1)||0;
  const floor=Math.min(sorted[Math.floor(sorted.length/8)]||0,peak/8);
  const limit=Math.max(1e-7,peak*.012,floor*3);
  const first=power.findIndex(x=>x>limit), last=power.findLastIndex(x=>x>limit);
  if(first<0 || last-first<11 || last-first>105) throw Error("I didn’t get one clear phrase. Tap Record to try this sample again.");
  return frames.slice(Math.max(0,first-2),last+3);
}
export function distance(a,b) {
  if(Math.max(a.length,b.length)>1.85*Math.min(a.length,b.length))return 1;
  let prev=new Float64Array(b.length+1).fill(Infinity);prev[0]=0;
  for(const row of a){
    const next=new Float64Array(b.length+1).fill(Infinity);
    for(let j=1;j<=b.length;j++){
      const cost=Math.max(0,1-row.reduce((v,x,i)=>v+x*b[j-1][i],0)/10000);
      next[j]=cost+Math.min(prev[j-1],prev[j]+.055,next[j-1]+.055);
    }
    prev=next;
  }
  return prev[b.length]/Math.max(a.length,b.length);
}
export function makeProfile([a,b,check,other]){
  const positive=Math.max(distance(a,b),distance(a,check),distance(b,check));
  const negative=Math.max(distance(a,other),distance(b,other));
  const threshold=Math.min(.32,positive+.025,negative-.035);
  if(threshold<positive || threshold<=0) throw Error("The examples were too different, or the comparison sounded too similar. Start again in a quieter spot.");
  return {version:1,name:"Moto",threshold,templates:[a,b]};
}
