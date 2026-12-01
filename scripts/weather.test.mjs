import test from "node:test";
import assert from "node:assert/strict";
import {weather} from "../server/weather.mjs";

const boston={name:"Boston",admin1:"Massachusetts",country_code:"US",population:675000,latitude:42.36,longitude:-71.06};

test("weather asks for a location when missing, unknown or ambiguous",async()=>{
  const towns=async()=>Response.json({results:[boston,{...boston,admin1:"Georgia",population:500000}]});
  assert.ok((await weather({},()=>assert.fail())).clarify);
  assert.ok((await weather({city:"Boston",region:"California"},towns)).clarify);
  assert.equal((await weather({city:"Boston"},towns)).choices.length,2);
});

test("weather reports the named city's local forecast and rejects stale current conditions",async t=>{
  const now=Date.UTC(2026,10,30,22);
  t.mock.method(Date,"now",()=>now);
  let time="2026-11-30T17:00";
  const fetcher=async input=>{
    const url=new URL(input);
    if (url.pathname==="/v1/search") {
      assert.equal(url.searchParams.get("countryCode"),"US");
      return Response.json({results:[boston]});
    }
    assert.equal(url.searchParams.get("temperature_unit"),"fahrenheit");
    return Response.json({timezone:"America/New_York",utc_offset_seconds:-18000,
      current:{time,temperature_2m:47.7,weather_code:3},daily:{time:["2026-11-30"],
        weather_code:[3],temperature_2m_max:[49],temperature_2m_min:[40],precipitation_probability_max:[30]}});
  };
  const request={city:"Boston",region:"Massachusetts",country_code:"us"};
  const result=await weather(request,fetcher);
  assert.equal(result.current.conditions,"overcast");
  assert.equal(result.current.temperature,47.7);
  assert.equal(result.days[0].rainOrSnowPercent,30);
  assert.equal(new URL(result.sources[0].url).hostname,"api.open-meteo.com");
  time="2026-11-29T17:00";
  await assert.rejects(weather(request,fetcher),/stale/);
});

test("a failed or unmatched public forecast falls back to a search for the original question",async()=>{
  const {publicLookup}=await import("../server/web-lookup.mjs");
  const request={kind:"weather",city:"Boston",question:"Will it rain on Friday afternoon?"};
  for (const forecast of [async()=>{throw Error("timeout");},async()=>({unmatched:true,clarify:"Which city?"})]) {
    const answer=await publicLookup(request,{},forecast,async query=>{
      assert.match(query,/Friday afternoon/); assert.match(query,/Boston/);
      return {answer:"Rain is expected.",sources:[{url:"https://example.org/forecast"}]};
    });
    assert.match(answer.answer,/Rain/);
  }
  const choices={clarify:"Which town?",choices:["Springfield, Illinois","Springfield, Massachusetts"]};
  assert.deepEqual(await publicLookup(request,{},async()=>choices,()=>assert.fail()),choices);
  assert.equal(await publicLookup({query:"When does the museum open?"},{},()=>assert.fail(),async q=>q),"When does the museum open?");
});

test("a completed general web search may attribute results to a named data API without a URL",async t=>{
  const {webLookup}=await import("../server/web-lookup.mjs");
  let sources=[{type:"api",name:"example-data-provider"}];
  t.mock.method(globalThis,"fetch",async()=>Response.json({output:[
    {type:"web_search_call",status:"completed",action:{sources}},
    {type:"message",content:[{type:"output_text",text:"The observed reading is 72.",annotations:[]}]}
  ]}));
  const result=await webLookup("What is the latest reading?",{});
  assert.deepEqual(result.sources,[{type:"api",title:"example-data-provider"}]);
  sources=[];
  await assert.rejects(webLookup("What is the latest reading?",{}),/no verifiable sources/);
});
