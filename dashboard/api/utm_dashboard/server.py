"""
FastAPI server: Kafka consumer thread -> LiveView -> WebSocket broadcast every 250 ms.

    GET  /            built web UI (dashboard/web/dist), if present
    WS   /ws          snapshot on connect, then deltas
    GET  /api/snapshot  the same snapshot over HTTP (debugging)
    GET  /metrics     Prometheus
"""
from __future__ import annotations

import asyncio
import json
import logging
import os
import threading
import uuid
from contextlib import asynccontextmanager
from pathlib import Path

import httpx
from fastapi import FastAPI, WebSocket, WebSocketDisconnect
from fastapi.responses import JSONResponse, PlainTextResponse
from fastapi.staticfiles import StaticFiles
from prometheus_client import CONTENT_TYPE_LATEST, Counter, Gauge, generate_latest

from .view import LiveView

log = logging.getLogger("utm_dashboard")

KAFKA = os.environ.get("UTM_KAFKA", "localhost:9092")
DISCOVERY = os.environ.get("UTM_DISCOVERY", "http://localhost:8081")
USS_FOR_ZONES = os.environ.get("UTM_USS", "http://localhost:8082")
TOPICS = ["utm.telemetry", "utm.alerts", "utm.intents", "utm.commands"]
WEB_DIST = Path(__file__).resolve().parents[2] / "web" / "dist"

MESSAGES = Counter("utm_dashboard_messages_total", "Kafka messages applied to the live view", ["topic"])
CLIENTS = Gauge("utm_dashboard_clients", "Connected WebSocket clients")

view = LiveView()
lock = threading.Lock()
clients: set[WebSocket] = set()
stop = threading.Event()


def seed() -> None:
    """Intents and zones that existed before we connected (Kafka is read from 'latest')."""
    with httpx.Client(timeout=5) as http:
        try:
            for intent in http.get(f"{DISCOVERY}/v1/intents").raise_for_status().json():
                with lock:
                    view.upsert_intent(intent)
        except httpx.HTTPError as e:
            log.warning("could not load active intents from %s: %s", DISCOVERY, e)
        try:
            zones = http.get(f"{USS_FOR_ZONES}/v1/airspace/zones").raise_for_status().json()
            with lock:
                view.zones = zones
        except httpx.HTTPError as e:
            log.warning("could not load restricted zones from %s: %s", USS_FOR_ZONES, e)


def consume() -> None:
    from confluent_kafka import Consumer

    consumer = Consumer({
        "bootstrap.servers": KAFKA,
        "group.id": f"utm-dashboard-{uuid.uuid4().hex[:8]}",  # every dashboard instance sees everything
        "auto.offset.reset": "latest",
        "enable.auto.commit": False,
    })
    consumer.subscribe(TOPICS)
    log.info("consuming %s from %s", ", ".join(TOPICS), KAFKA)
    try:
        while not stop.is_set():
            msgs = consumer.consume(num_messages=500, timeout=0.1)
            if not msgs:
                continue
            with lock:
                for m in msgs:
                    if m.error():
                        continue
                    try:
                        view.apply(m.topic(), json.loads(m.value()))
                        MESSAGES.labels(m.topic()).inc()
                    except (ValueError, KeyError, TypeError) as e:
                        log.debug("skipping malformed %s message: %s", m.topic(), e)
    finally:
        consumer.close()


async def broadcast() -> None:
    while True:
        await asyncio.sleep(0.25)
        with lock:
            view.expire()
            delta = view.drain()
        if delta is None or not clients:
            continue
        text = json.dumps(delta, separators=(",", ":"))
        dead = []
        for ws in list(clients):
            try:
                await ws.send_text(text)
            except Exception:
                dead.append(ws)
        for ws in dead:
            clients.discard(ws)
        CLIENTS.set(len(clients))


@asynccontextmanager
async def lifespan(app: FastAPI):
    await asyncio.to_thread(seed)
    worker = threading.Thread(target=consume, name="kafka", daemon=True)
    worker.start()
    task = asyncio.create_task(broadcast())
    yield
    task.cancel()
    stop.set()


app = FastAPI(title="UTM dashboard", lifespan=lifespan)


@app.websocket("/ws")
async def ws_endpoint(ws: WebSocket) -> None:
    await ws.accept()
    with lock:
        snap = view.snapshot()
    await ws.send_text(json.dumps(snap, separators=(",", ":")))
    clients.add(ws)
    CLIENTS.set(len(clients))
    try:
        while True:
            await ws.receive_text()  # nothing expected from the browser; keeps the socket open
    except WebSocketDisconnect:
        pass
    finally:
        clients.discard(ws)
        CLIENTS.set(len(clients))


@app.get("/api/snapshot")
def snapshot() -> JSONResponse:
    with lock:
        return JSONResponse(view.snapshot())


@app.get("/metrics")
def metrics() -> PlainTextResponse:
    return PlainTextResponse(generate_latest(), media_type=CONTENT_TYPE_LATEST)


if WEB_DIST.is_dir():
    app.mount("/", StaticFiles(directory=WEB_DIST, html=True), name="web")
