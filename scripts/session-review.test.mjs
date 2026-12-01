import test from "node:test";
import assert from "node:assert/strict";
import {reviewEnded} from "../server/session-review.mjs";

test("completed-session review retries a transient failure and shares one generation across duplicate end events",async()=>{
  const session={id:"fixture",ended:true,lines:[{role:"You",text:"Revisa mi nota."}]};
  const transaction=async operation=>operation({state:{sessions:[session]},save(){}});
  let calls=0;
  await reviewEnded(session.id,transaction,async()=>{calls++;throw Error("Temporary outage");});
  assert.equal(session.review.status,"retry");
  assert.ok(session.review.retryAfter>Date.now());
  await reviewEnded(session.id,transaction,async()=>assert.fail("Backoff was ignored"));
  session.review.retryAfter=0;
  const report={score:4,outcome:"The note was read back.",observations:[],suggestions:[]};
  let finish;
  const model=()=>{calls++;return new Promise(resolve=>{finish=resolve;});};
  const first=reviewEnded(session.id,transaction,model);
  await reviewEnded(session.id,transaction,model);
  finish(report);
  await first;
  await reviewEnded(session.id,transaction,model);
  assert.equal(calls,2);
  assert.deepEqual(session.review,{status:"ready",...report});
});

test("unfinished and empty conversations have no billable model request",async()=>{
  const s={id:"fixture",ended:false,lines:[{role:"Phone",text:"Working cue"}]};
  const transaction=async operation=>operation({state:{sessions:[s]},save(){}});
  const model=()=>assert.fail("No user turns to grade");
  await reviewEnded(s.id,transaction,model);
  assert.equal(s.review,undefined);
  s.ended=true;
  await reviewEnded(s.id,transaction,model);
  assert.equal(s.review.score,null);
  assert.deepEqual(s.review.suggestions,[]);
});
