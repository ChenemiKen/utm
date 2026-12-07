"""python -m utm_dashboard [--port 8090]"""
import argparse
import logging

import uvicorn


def main() -> None:
    p = argparse.ArgumentParser(prog="utm_dashboard")
    p.add_argument("--host", default="0.0.0.0", help="all interfaces, so Prometheus in Docker can scrape /metrics")
    p.add_argument("--port", type=int, default=8090)
    args = p.parse_args()
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)-5s %(name)s: %(message)s",
                        datefmt="%H:%M:%S")
    uvicorn.run("utm_dashboard.server:app", host=args.host, port=args.port, log_level="warning")


if __name__ == "__main__":
    main()
