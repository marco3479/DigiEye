import { createHash, timingSafeEqual } from "node:crypto";


export const cloudOrigin = process.env.DIGIEYE_CLOUD_ORIGIN ||
  (process.env.VERCEL_PROJECT_PRODUCTION_URL ? `https://${process.env.VERCEL_PROJECT_PRODUCTION_URL}` : "https://example.invalid");

export function json(status, value) {
  return Response.json(value, {status, headers:{"Cache-Control":"no-store"}});
}

export async function readBody(request, limit) {
  if (Number(request.headers.get("content-length")) > limit) throw new RangeError();
  const chunks = [];
  let size = 0;
  for await (const chunk of request.body ?? []) {
    size += chunk.length;
    if (size > limit) throw new RangeError();
    chunks.push(chunk);
  }
  return Buffer.concat(chunks);
}


export function pairedDevice(request) {
  const expected = process.env.DIGIEYE_DEVICE_SHA256;
  const token = /^Bearer ([a-f0-9]{64})$/.exec(request.headers.get("authorization") ?? "")?.[1];
  return !!token && /^[0-9a-f]{64}$/.test(expected ?? "") &&
    timingSafeEqual(createHash("sha256").update(token).digest(),Buffer.from(expected,"hex"));
}
