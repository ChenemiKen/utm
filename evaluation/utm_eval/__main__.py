"""
Evaluation harness.

    python -m utm_eval plan  --suite all                      # list the runs, no services needed
    python -m utm_eval run   --suite all --repeats 3          # needs Docker infra up and ports 8081-8085, 9101 free
    python -m utm_eval run   --suite safety --quick           # smoke test: 1 repeat, smaller sets
    python -m utm_eval analyse results/<dir>                  # summary.csv, report.md, figures/

`run` analyses automatically at the end, and after every run, so a long suite that is interrupted
still leaves a usable report.
"""
from __future__ import annotations

import argparse
import json
import logging
import sys
import time
from pathlib import Path

from . import analyse, experiments
from .services import ROOT, Stack

log = logging.getLogger("utm_eval")


def _suites(text: str) -> list[str]:
    names = list(experiments.SUITES) if text == "all" else text.split(",")
    unknown = [n for n in names if n not in experiments.SUITES]
    if unknown:
        raise SystemExit(f"unknown suite(s) {unknown}; choose from {list(experiments.SUITES)} or 'all'")
    return names


def _estimate_min(specs) -> float:
    secs = sum((15 if s.book_only else s.lead_s + s.duration_s + 15) for s in specs)
    topologies = len({(s.topology, s.avoidance) for s in specs}) + sum(1 for s in specs if s.kill)
    return (secs + topologies * 120) / 60


def cmd_plan(args) -> int:
    specs = experiments.plan(_suites(args.suite), args.repeats, args.quick)
    for i, s in enumerate(specs, 1):
        print(f"r{i:03d} {s.config:<36} repeat {s.repeat}  {s.topology:<7} avoidance={s.avoidance}"
              f"{'  kill=' + s.kill if s.kill else ''}")
    print(f"{len(specs)} runs, roughly {_estimate_min(specs):.0f} min")
    return 0


def cmd_run(args) -> int:
    from .runner import Runner

    specs = experiments.plan(_suites(args.suite), args.repeats, args.quick)
    # absolute: the gateway subprocess runs from the repo root and writes its result file into this directory
    out = Path(args.out).resolve() if args.out else ROOT / "evaluation" / "results" / (
        time.strftime("%Y%m%d-%H%M%S") + f"-{args.suite.replace(',', '+')}{'-quick' if args.quick else ''}")
    (out / "logs").mkdir(parents=True, exist_ok=True)
    (out / "plan.json").write_text(json.dumps([s.to_dict() for s in specs], indent=1), encoding="utf-8")
    fh = logging.FileHandler(out / "harness.log", encoding="utf-8")
    fh.setFormatter(logging.Formatter("%(asctime)s %(levelname)-5s %(name)s: %(message)s"))
    logging.getLogger().addHandler(fh)
    log.info("%d runs -> %s (about %.0f min)", len(specs), out, _estimate_min(specs))

    stack = Stack(out / "logs", heap=args.heap)
    runner = Runner(stack, out)
    failures = 0
    try:
        stack.start_base()
        index = 0
        for spec in specs:
            index += 1
            i = index
            try:
                rec = runner.execute(spec, i)
                if rec.get("host_stall"):  # one retry; the stalled record stays on disk, flagged and excluded
                    index += 1
                    i = index
                    log.warning("retrying %s as r%03d", spec.config, i)
                    rec = runner.execute(spec, i)
                g = rec.get("gateway") or {}
                sep = g.get("separation") or {}
                log.info("r%03d done: %s violations=%s min=%s alerts=%s commands=%d", i, spec.config,
                         sep.get("violation_ticks"), None if sep.get("min_horizontal_m") is None
                         else round(sep["min_horizontal_m"]), rec["tactical"]["alerts_by_type"], len(rec["commands"]))
            except Exception:  # one bad run must not lose a multi-hour suite
                failures += 1
                log.exception("r%03d %s failed", i, spec.config)
            try:
                analyse.analyse(out)
            except SystemExit:
                pass
            except Exception:
                log.exception("analysis failed (runs are kept)")
    except KeyboardInterrupt:
        log.warning("interrupted")
    finally:
        stack.stop_all()
    print(f"results: {out}  ({failures} failed run(s))")
    if (out / "report.md").exists():
        print(f"report:  {out / 'report.md'}")
    return 1 if failures else 0


def cmd_analyse(args) -> int:
    print(analyse.analyse(Path(args.results)))
    return 0


def main(argv=None) -> int:
    p = argparse.ArgumentParser(prog="utm_eval")
    sub = p.add_subparsers(dest="cmd", required=True)
    for name, fn in (("plan", cmd_plan), ("run", cmd_run)):
        s = sub.add_parser(name)
        s.add_argument("--suite", default="all", help=f"comma list of {list(experiments.SUITES)} or 'all'")
        s.add_argument("--repeats", type=int, default=3)
        s.add_argument("--quick", action="store_true", help="smaller configurations for a smoke test")
        s.set_defaults(func=fn)
        if name == "run":
            s.add_argument("--out", default=None, help="results directory (default evaluation/results/<time>)")
            s.add_argument("--heap", default="512m", help="max heap per JVM, the same for every node")
    a = sub.add_parser("analyse")
    a.add_argument("results")
    a.set_defaults(func=cmd_analyse)
    args = p.parse_args(argv)
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)-5s %(name)s: %(message)s",
                        datefmt="%H:%M:%S")
    logging.getLogger("httpx").setLevel(logging.WARNING)  # health polls and scrapes are not news
    return args.func(args)


if __name__ == "__main__":
    sys.exit(main())
