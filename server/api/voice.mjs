import {observed,recordError} from "../diagnostics.mjs";
import {voiceRequest} from "../voice-request.mjs";
import {json, readBody, pairedDevice} from "../cloud-http.mjs";

export default {fetch:observed("voice", async request => {
    const expected = process.env.DIGIEYE_DEVICE_SHA256;
    if (!/^[0-9a-f]{64}$/.test(expected ?? "") || !process.env.OPENAI_API_KEY) {
      return json(503,{error:"DigiEye hosting setup is incomplete."});
    }
    if (!pairedDevice(request)) {
      return json(401,{error:"Pair this device first."});
    }
    if (request.method !== "POST") return json(405,{error:"Use POST."});
    const op = new URL(request.url).searchParams.get("op");
    if (op === "status") return json(200,{connected:true,service:"digieye-cloud"});
    const rawName = request.headers.get("x-digieye-name") ?? "";
    let name;
    try { name = decodeURIComponent(rawName); } catch (error) { recordError("assistant.name",error); return json(400,{error:"Invalid assistant name."}); }
    if (!/^\p{L}{2,24}$/u.test(name)) name = "Digi";
    try {
      return await voiceRequest({path:"/"+op, contentType:request.headers.get("content-type"),
        read:limit=>readBody(request,limit),name, phoneTools:Number(request.headers.get("x-digieye-phone-tools")),headers:{Authorization:"Bearer "+process.env.OPENAI_API_KEY}},json);
    } catch(error) {
      recordError("voice.request",error);
      return json(error instanceof RangeError ? 413 : error instanceof SyntaxError ? 400 : 502,
        {error:"Could not complete the request."});
    }
})};
