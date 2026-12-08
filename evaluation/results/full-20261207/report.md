# Evaluation results

Mean over repeats, [min–max] where repeats differ. Ground-truth separation comes from the scenario runner (every drone pair, every tick, 50 m / 15 m minima), independent of the USS nodes. Detection latency is exact per alert (gateway send → alert raised); service latencies are interpolated from histogram deltas scraped immediately before and after each run.

## Safety: tactical deconfliction

| configuration | runs | violation ticks | runs with violation | closest approach | predicted-conflict alerts | commands | victim moved | detection p95 | command latency p50 |
|---|---|---|---|---|---|---|---|---|---|
| deviate/central/avoid | 3 | 0 | 0/3 | 251 m [248–255] | 2 | 2 | 0/3 | 78 ms [73–84] | 21 ms [15–27] |
| deviate/central/detect-only | 3 | 0 | 0/3 | 53 m [50–58] | 4 | 0 | 0/3 | 139 ms [94–205] | – |
| deviate/dist2/avoid | 3 | 0 | 0/3 | 248 m [239–257] | 2 | 2 | 0/3 | 73 ms [66–78] | 16 ms [13–19] |
| deviate/dist2/detect-only | 3 | 0 | 0/3 | 57 m [55–58] | 4 [3–4] | 0 | 0/3 | 85 ms [84–86] | – |
| head-on/dist2/avoid | 3 | 5 [4–5] | 3/3 | 7 m [2–11] | 2 | 2 | – | 86 ms [62–111] | 19 ms [10–24] |
| head-on/dist2/detect-only | 3 | 24 [24–25] | 3/3 | 7 m [7–8] | 1 | 0 | – | 77 ms [71–81] | – |

*Victim moved*: runs in which the conforming drone (drone 02) received any command. Right of way says only the stray should manoeuvre unless escalation kicks in.

## Fault tolerance: a USS crashes mid-flight

The node is killed 20 s after take-off; drone 01 strays into drone 02's volume at 40 s.

| configuration | runs | violation ticks | runs with violation | closest approach | stray moved | victim moved | predicted-conflict alerts | flights that could not end |
|---|---|---|---|---|---|---|---|---|
| central/kill-central | 3 | 0 | 0/3 | 59 m [57–62] | 0/3 | 0/3 | 0 | 2 |
| central/no-fault | 3 | 0 | 0/3 | 253 m [248–256] | 3/3 | 0/3 | 2 | 0 |
| dist2/kill-stray-uss | 3 | 0 | 0/3 | 57 m [51–65] | 0/3 | 3/3 | 2 | 1 |
| dist2/kill-victim-uss | 3 | 0 | 0/3 | 116 m [51–241] | 3/3 | 0/3 | 1 | 1 |
| dist2/no-fault | 3 | 0 | 0/3 | 252 m [247–256] | 3/3 | 0/3 | 2 | 0 |

## Scalability: N drones, no conflicts

| topology | drones | runs | consume p95 | consume p99 | tactical p95 | ingest p95 | plan p95 (client) | CPU s / min (all services) | CPU s (busiest USS) | reports consumed per report sent | USS→USS notifications | violation ticks | gateway overruns |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| centralised (1 USS) | 10 | 2 | 104 ms [103–104] | 113 ms [106–120] | 6.1 ms [5.7–6.5] | 98 ms [98–98] | 89 ms [57–121] | 4.2 s [3.4–5.0] | 6.5 s [4.9–8.2] | 1.0 | 0 | 0 | 0 |
| centralised (1 USS) | 25 | 2 | 153 ms [145–160] | 185 ms [167–203] | 5.7 ms [5.4–6.0] | 98 ms [98–99] | 68 ms [54–82] | 5.9 s [4.9–6.8] | 9.3 s [7.3–11.4] | 1.0 | 0 | 0 | 0 |
| centralised (1 USS) | 50 | 2 | 227 ms [226–228] | 293 ms [289–296] | 5.4 ms [5.4–5.4] | 98 ms [98–98] | 66 ms [62–71] | 7.9 s [7.2–8.7] | 13.4 s [11.6–15.3] | 1.0 | 0 | 0 | 0 |
| centralised (1 USS) | 100 | 2 | 572 ms [570–574] | 700 ms [694–707] | 7.8 ms [7.8–7.8] | 138 ms [138–138] | 107 ms [71–142] | 16.1 s [15.1–17.1] | 27.8 s [26.2–29.4] | 1.0 | 0 | 0 | 12 [11–13] |
| distributed (2 USS) | 10 | 2 | 104 ms [103–105] | 128 ms [125–130] | 8.3 ms [6.8–9.7] | 99 ms [99–99] | 165 ms [102–228] | 8.7 s [6.8–10.7] | 7.7 s [5.7–9.7] | 2.0 | 27 | 0 | 0 |
| distributed (2 USS) | 25 | 2 | 145 ms [122–168] | 185 ms [130–239] | 7.8 ms [6.2–9.4] | 109 ms [99–119] | 103 ms [69–137] | 12.0 s [7.9–16.1] | 11.2 s [6.9–15.5] | 2.0 | 70 [69–72] | 0 | 0 |
| distributed (2 USS) | 50 | 2 | 201 ms [168–234] | 262 ms [199–325] | 7.6 ms [6.2–9.1] | 105 ms [100–110] | 142 ms [74–210] | 17.5 s [12.2–22.8] | 16.4 s [10.4–22.3] | 2.0 | 142 [140–145] | 0 | 0 |
| distributed (2 USS) | 100 | 2 | 409 ms [372–447] | 533 ms [471–596] | 8.9 ms [8.2–9.7] | 143 ms [141–145] | 114 ms [85–143] | 26.4 s [21.9–30.9] | 23.4 s [20.0–26.7] | 2.0 | 288 [286–289] | 0 | 21 [10–32] |
| distributed (4 USS) | 10 | 2 | 132 ms [105–160] | 172 ms [162–182] | 19.5 ms [12.8–26.2] | 128 ms [124–131] | 155 ms [140–170] | 26.5 s [15.6–37.3] | 15.8 s [8.8–22.8] | 4.0 | 58 [54–62] | 0 | 0 |
| distributed (4 USS) | 25 | 2 | 173 ms [161–185] | 211 ms [202–221] | 16.1 ms [14.7–17.5] | 140 ms [140–141] | 124 ms [95–152] | 32.2 s [21.9–42.5] | 18.9 s [11.8–25.9] | 4.0 | 196 [195–198] | 0 | 0 |
| distributed (4 USS) | 50 | 2 | 244 ms [216–272] | 306 ms [275–338] | 14.7 ms [13.6–15.8] | 183 ms [155–211] | 155 ms [133–177] | 40.2 s [29.4–51.0] | 21.9 s [15.2–28.6] | 4.0 | 375 [370–380] | 0 | 0 |
| distributed (4 USS) | 100 | 2 | 523 ms [478–569] | 783 ms [654–912] | 18.5 ms [16.8–20.1] | 230 ms [228–233] | 224 ms [163–286] | 36.9 s [34.1–39.8] | 20.7 s [18.3–23.2] | 4.0 | 867 [865–869] | 0 | 59 [56–62] |

## Strategic deconfliction under contention

Every drone asks for the same volume; 10 submissions in flight at once, spread over the nodes. Offered alternatives are taken up to 5 times in a row (suggestions are not reserved, so a concurrent request can take one first). *Double bookings* is the independent oracle's count of accepted pairs that conflict (must be 0).

| topology | plans | runs | accepted | double bookings | plan p50 | plan p95 | registration p95 (DSS) | booking wall time | outcomes (first run) |
|---|---|---|---|---|---|---|---|---|---|
| centralised (1 USS) | 30 | 3 | 7.7 [7.0–8.0] | 0 | 102 ms [67–142] | 177 ms [85–327] | 50 ms [29–92] | 0.7 s [0.4–1.1] | ACCEPTED=1;ALTERNATIVE->ACCEPTED=1;ALTERNATIVEx2->ACCEPTED=2;ALTERNATIVEx3->ACCEPTED=2;ALTERNATIVEx4->ACCEPTED=1;ALTERNATIVEx5->ACCEPTED=1;ALTERNATIVEx5->ALTERNATIVE_OFFERED=4;REJECTED_CONFLICT=18 |
| distributed (2 USS) | 30 | 3 | 6.7 [6.0–7.0] | 0 | 154 ms [124–210] | 274 ms [178–330] | 39 ms [30–46] | 1.0 s [0.7–1.3] | ACCEPTED=1;ALTERNATIVE->ACCEPTED=1;ALTERNATIVEx2->ACCEPTED=1;ALTERNATIVEx3->ACCEPTED=1;ALTERNATIVEx4->ACCEPTED=1;ALTERNATIVEx5->ACCEPTED=1;ALTERNATIVEx5->ALTERNATIVE_OFFERED=5;REJECTED_CONFLICT=19 |
| distributed (4 USS) | 30 | 3 | 8.0 [7.0–9.0] | 0 | 200 ms [174–228] | 342 ms [288–378] | 94 ms [48–187] | 1.6 s [1.4–1.9] | ACCEPTED=1;ALTERNATIVE->ACCEPTED=1;ALTERNATIVEx2->ACCEPTED=1;ALTERNATIVEx3->ACCEPTED=2;ALTERNATIVEx4->ACCEPTED=1;ALTERNATIVEx5->ACCEPTED=3;ALTERNATIVEx5->ALTERNATIVE_OFFERED=3;REJECTED_CONFLICT=18 |

## Figures

![scale_consume_p95](figures/scale_consume_p95.png)
![scale_tactical_p95](figures/scale_tactical_p95.png)
![scale_cpu](figures/scale_cpu.png)
![scale_plan_p95](figures/scale_plan_p95.png)
![safety_separation](figures/safety_separation.png)
![fault_separation](figures/fault_separation.png)

## Threats to validity

- All processes share one machine: distributed nodes compete for the same CPU, so the distributed topologies cannot show horizontal speed-up; per-node work and total CPU are the fair comparison.
- The centralised baseline is the same USS software with every operator on one node: the comparison isolates the architectural variable but is not a different product's implementation.
- The discovery service (DSS) is shared by every topology and is a single instance here; in ASTM F3548 it is a replicated pool. Its failure is out of scope for the fault experiment.
- Simulated drones with seeded GNSS noise; real vehicles add control lag the simulator lacks.

## Test rig at capacity

In these runs the scenario runner (one loop simulating every drone) fell behind its 1 Hz schedule because the services and the simulator share one machine's CPU. They are kept in the tables: the system still ran, but its latencies there include rig saturation.

- r060 scale/grid100/dist4 (repeat 0): longest telemetry gap 3.3 s, 56 overrun ticks

## Excluded runs

Not in the tables. A host pause freezes every process, so its measurements are not the system's.

- r059 scale/grid100/dist4 (repeat 0): superseded by a later retry of the same repeat
