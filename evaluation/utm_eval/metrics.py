"""
Per-run service metrics, read straight from each process's Prometheus endpoint.

The harness scrapes every service immediately before and after a run and subtracts: counters and
histogram buckets then cover exactly that run, with no dependence on Prometheus's 5 s scrape
alignment or retention. Quantiles are interpolated within buckets the way PromQL's
histogram_quantile does, so they agree with the Grafana panels.
"""
from __future__ import annotations

import math
from typing import Iterable

import httpx
from prometheus_client.parser import text_string_to_metric_families

Key = tuple[str, tuple[tuple[str, str], ...]]
Samples = dict[Key, float]


def parse(text: str) -> Samples:
    out: Samples = {}
    for family in text_string_to_metric_families(text):
        for s in family.samples:
            out[(s.name, tuple(sorted(s.labels.items())))] = float(s.value)
    return out


def scrape(url: str, timeout_s: float = 5.0) -> Samples | None:
    """None if the process is not answering (e.g. a node killed by a fault-injection run)."""
    try:
        r = httpx.get(url, timeout=timeout_s)
        r.raise_for_status()
        return parse(r.text)
    except (httpx.HTTPError, ValueError):
        return None


def diff(after: Samples, before: Samples | None) -> Samples:
    """after - before for every sample; a series that is new (or reset by a restart) counts from zero."""
    before = before or {}
    out: Samples = {}
    for k, v in after.items():
        b = before.get(k, 0.0)
        out[k] = v - b if v >= b else v
    return out


def _matches(labels: tuple[tuple[str, str], ...], want: dict[str, str]) -> bool:
    d = dict(labels)
    return all(d.get(k) == v for k, v in want.items())


def total(samples: Iterable[Samples], name: str, **labels: str) -> float:
    """Sum of every sample called `name` whose labels include `labels`, across all given scrapes."""
    return sum(v for s in samples for (n, l), v in s.items() if n == name and _matches(l, labels))


def buckets(samples: Iterable[Samples], base: str, **labels: str) -> list[tuple[float, float]]:
    """Cumulative (le, count) for histogram `base`, summed over matching series and scrapes."""
    acc: dict[float, float] = {}
    for s in samples:
        for (n, l), v in s.items():
            if n != f"{base}_bucket" or not _matches(l, labels):
                continue
            le = dict(l)["le"]
            bound = math.inf if le in ("+Inf", "inf") else float(le)
            acc[bound] = acc.get(bound, 0.0) + v
    return sorted(acc.items())


def quantile(cumulative: list[tuple[float, float]], q: float) -> float | None:
    """PromQL histogram_quantile semantics: linear interpolation inside the bucket that holds rank q*count."""
    if not cumulative or cumulative[-1][1] <= 0:
        return None
    count = cumulative[-1][1]
    rank = q * count
    prev_bound, prev_count = 0.0, 0.0
    for bound, c in cumulative:
        if c >= rank:
            if math.isinf(bound):
                return prev_bound  # in the overflow bucket: the best we can say is "at least the last bound"
            if c == prev_count:
                return bound
            return prev_bound + (bound - prev_bound) * (rank - prev_count) / (c - prev_count)
        prev_bound, prev_count = bound, c
    return prev_bound


def summarise(samples: list[Samples], base: str, scale: float = 1.0, **labels: str) -> dict:
    """count, mean, p50/p95/p99 of a histogram (scale converts units, e.g. 1000 for seconds -> ms)."""
    cum = buckets(samples, base, **labels)
    n = cum[-1][1] if cum else 0.0
    s = total(samples, f"{base}_sum", **labels)
    out = {"count": int(round(n)), "mean": (s / n * scale) if n else None}
    for q in (0.5, 0.95, 0.99):
        v = quantile(cum, q)
        out[f"p{int(q * 100)}"] = None if v is None else v * scale
    return out
