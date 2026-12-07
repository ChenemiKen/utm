"""Client for a USS node's operator API (/v1/operations). The gateway only ever talks to its own USS."""
from __future__ import annotations

from dataclasses import dataclass

import httpx

from .model import OperationalIntent, Volume4D


class UssError(RuntimeError):
    def __init__(self, status: int, detail: str):
        super().__init__(f"HTTP {status}: {detail}")
        self.status = status


@dataclass(frozen=True)
class PlanResult:
    status: str  # ACCEPTED, ALTERNATIVE_OFFERED, REJECTED_*
    intent: OperationalIntent | None
    suggestion: Volume4D | None
    notes: list[str]


class UssClient:
    def __init__(self, base_url: str, timeout_s: float = 10.0):
        self.base_url = base_url.rstrip("/")
        self.http = httpx.Client(base_url=self.base_url, timeout=timeout_s)
        self._uss_id: str | None = None

    def close(self) -> None:
        self.http.close()

    def submit(self, drone_id: str, volume: Volume4D) -> PlanResult:
        r = self.http.post("/v1/operations", json={"droneId": drone_id, "volume": volume.to_json()})
        if r.status_code not in (201, 409, 422):
            raise UssError(r.status_code, r.text)
        body = r.json()
        return PlanResult(
            status=body["status"],
            intent=OperationalIntent.from_json(body["intent"]) if body.get("intent") else None,
            suggestion=Volume4D.from_json(body["suggestion"]) if body.get("suggestion") else None,
            notes=body.get("notes") or [],
        )

    def get(self, intent_id: str) -> OperationalIntent:
        return OperationalIntent.from_json(self._call("GET", f"/v1/operations/{intent_id}"))

    def activate(self, intent_id: str) -> OperationalIntent:
        return OperationalIntent.from_json(self._call("POST", f"/v1/operations/{intent_id}/activate"))

    def end(self, intent_id: str) -> OperationalIntent:
        return OperationalIntent.from_json(self._call("POST", f"/v1/operations/{intent_id}/end"))

    def _call(self, method: str, path: str) -> dict:
        r = self.http.request(method, path)
        if r.status_code != 200:
            try:
                detail = r.json().get("detail", r.text)
            except ValueError:
                detail = r.text
            raise UssError(r.status_code, detail)
        return r.json()
