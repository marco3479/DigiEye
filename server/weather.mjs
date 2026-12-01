const codes = new Map([
  [0,"clear"],[1,"mostly clear"],[2,"partly cloudy"],[3,"overcast"],[45,"fog"],[48,"freezing fog"],
  [51,"light drizzle"],[53,"drizzle"],[55,"heavy drizzle"],[56,"light freezing drizzle"],[57,"heavy freezing drizzle"],
  [61,"light rain"],[63,"rain"],[65,"heavy rain"],[66,"light freezing rain"],[67,"heavy freezing rain"],
  [71,"light snow"],[73,"snow"],[75,"heavy snow"],[77,"snow grains"],[80,"light rain showers"],[81,"rain showers"],
  [82,"heavy rain showers"],[85,"light snow showers"],[86,"heavy snow showers"],[95,"thunderstorms"],
  [96,"thunderstorms with hail"],[99,"heavy thunderstorms with hail"],
]);
const condition = code => codes.get(code) ?? "condition unavailable";
const normalize = text => String(text ?? "").normalize("NFD").replace(/\p{M}/gu,"").toLowerCase().trim();
async function json(url, fetcher) {
  const response = await fetcher(url,{signal:AbortSignal.timeout(6000)});
  if (!response.ok) throw Error("Weather service unavailable.");
  return response.json();
}
export async function weather(input,fetcher=fetch) {
  const {city, region, country_code, unit} = input;
  if (typeof city!=="string" || !city.trim() || city.length>140) return {clarify:"Ask for the city or town."};
  const query=new URLSearchParams({name:city.trim(),count:"30",language:"en"});
  if (/^[a-z]{2}$/i.test(country_code ?? "")) query.set("countryCode",country_code.toUpperCase());
  const matches=(await json("https://geocoding-api.open-meteo.com/v1/search?"+query,fetcher)).results ?? [];
  const places=matches.filter(p=>(!region || normalize(p.admin1)===normalize(region)) &&
    (!country_code || normalize(p.country_code)===normalize(country_code)));
  const place=places[0];
  if (!place) return {unmatched:true,clarify:"No matching city and region. Ask for the spelling or a nearby city."};
  if (!region && places.length>1 && (place.population ?? 0)<3*(places[1].population ?? 1))
    return {clarify:"Which location?",choices:places.slice(0,4).map(p=>[p.name,p.admin1,p.country].filter(Boolean).join(", "))};
  const temp=unit==="celsius" || unit==="fahrenheit" ? unit : place.country_code==="US" ? "fahrenheit":"celsius";
  const forecast=new URL("https://api.open-meteo.com/v1/forecast");
  forecast.search=new URLSearchParams({latitude:String(place.latitude),longitude:String(place.longitude),timezone:"auto",temperature_unit:temp,
    forecast_days:"7",current:"temperature_2m,apparent_temperature,weather_code",daily:"weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max"}).toString();
  const data=await json(forecast,fetcher);
  const c=data.current,d=data.daily;
  if (!Number.isFinite(c?.temperature_2m) || !Array.isArray(d?.time) || !d.time.length) throw Error("Forecast data unavailable.");
  const asOf=Date.parse(c.time+"Z")-data.utc_offset_seconds*1000;
  if (!Number.isFinite(asOf) || Math.abs(Date.now()-asOf)>3*3600000) throw Error("Current weather data is stale.");
  return {location:[place.name,place.admin1,place.country_code].filter(Boolean).join(", "),timezone:data.timezone,unit:temp,
    current:{time:c.time,temperature:c.temperature_2m,feelsLike:c.apparent_temperature,conditions:condition(c.weather_code)},
    days:d.time.map((date,i)=>({date,conditions:condition(d.weather_code[i]),high:d.temperature_2m_max[i],low:d.temperature_2m_min[i],rainOrSnowPercent:d.precipitation_probability_max[i]})),
    sources:[{title:"Open-Meteo",url:forecast.href}]};
}
