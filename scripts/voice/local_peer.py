"""Loopback-only receiver for DigiEye's regular Android WebRTC offer. No external service."""
import asyncio
import hmac
import json
import os
import wave
from pathlib import Path

from aiohttp import web
from aiortc import AudioStreamTrack, RTCConfiguration, RTCPeerConnection, RTCSessionDescription
from aiortc.mediastreams import MediaStreamError
from av.audio.resampler import AudioResampler


async def session(request):
    token = Path(os.environ["DIGIEYE_TEST_TOKEN_FILE"]).read_text().strip()
    if not hmac.compare_digest(request.headers.get("Authorization", ""), "Bearer " + token):
        raise web.HTTPUnauthorized()
    offer = (await request.read()).decode()
    peer = RTCPeerConnection(RTCConfiguration(iceServers=[]))
    request.app["peers"].add(peer)
    index = len(request.app["files"]) + 1
    folder = Path(os.environ["DIGIEYE_TEST_AUDIO_DIR"])
    folder.mkdir(parents=True, exist_ok=True)
    path = folder / f"first-turn-{index}.wav"
    request.app["files"].append(path)
    async def record(track):
        resampler = AudioResampler(format="s16", layout="mono", rate=48000)
        with wave.open(str(path) + ".pending", "wb") as output:
            output.setparams((1, 2, 48000, 0, "NONE", ""))
            try:
                while True:
                    frame = await track.recv()
                    for mono in resampler.resample(frame):
                        output.writeframesraw(bytes(mono.planes[0])[:mono.samples * 2])
            except MediaStreamError:
                pass
        Path(str(path) + ".pending").rename(path)

    @peer.on("track")
    def track_received(track):
        if track.kind == "audio":
            asyncio.create_task(record(track))

    @peer.on("datachannel")
    def opened(channel):
        channel.send(json.dumps({"type": "session.started"}))
        @channel.on("message")
        def message(data):
            if json.loads(data).get("type") == "session.close":
                channel.send(json.dumps({"type": "session.closed"}))
                asyncio.create_task(peer.close())

    @peer.on("connectionstatechange")
    async def changed():
        if peer.connectionState == "failed":
            await peer.close()
        if peer.connectionState == "closed":
            request.app["peers"].discard(peer)

    await peer.setRemoteDescription(RTCSessionDescription(sdp=offer, type="offer"))
    peer.addTrack(AudioStreamTrack())
    await peer.setLocalDescription(await peer.createAnswer())
    return web.json_response({"sdp": peer.localDescription.sdp})


async def stop(app):
    await asyncio.gather(*(p.close() for p in list(app["peers"])))


app = web.Application()
app["peers"], app["files"] = set(), []
app.router.add_post("/session", session)
app.on_shutdown.append(stop)
web.run_app(app, host="127.0.0.1", port=int(os.environ["DIGIEYE_BACKEND_PORT"]), access_log=None)
