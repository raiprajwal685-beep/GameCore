# Device readout findings — 2027-01-02

Device: Xiaomi 25028RN03A (serenity), Android 15, UMS9230E, Mali GPU.

## Observed comparison

| Reading | Overclock active | Overclock inactive |
| --- | ---: | ---: |
| CPU policy0 minimum | 1612 MHz | 614 MHz |
| CPU policy6 minimum | 1820 MHz | 768 MHz |
| GPU minimum | 850 MHz | 384 MHz |
| GPU maximum | 850 MHz | 850 MHz |
| Refresh settings peak/min | 120 / 120 Hz | 90 / 90 Hz |

The minimum-frequency floors and refresh settings return to lower values after the GameCore session closes. This is expected session cleanup, not a persistence failure. The observed maximums remain at the device-reported stock ceilings; this is not evidence of an actual overclock beyond stock hardware limits.

## Telemetry gaps

- The device exposes a readable Mali devfreq current-frequency file and maximum-frequency file.
- The report did not find a readable GPU utilization/load file. GPU MHz must not be presented as GPU utilization.
- SurfaceFlinger layer discovery finds the Godot SurfaceView for the game, but the returned latency rows are unusable (`11111111`).
- The SurfaceFlinger service call used for the whole-screen update counter is denied under Shizuku and unavailable under root on this device.
- FPS, frame time and current refresh rate therefore remain unknown in this report. Do not synthesize values from clock frequency or unrelated counters.

## Follow-up

1. Keep clock floors temporary and restore the original values when the active session ends or thermal protection asks for release.
2. Treat a frequency write as successful only when its target file is read back at or above the requested floor; report partial success separately from full success.
3. Keep unsupported GPU utilization and FPS values null, with an explicit reason.
4. Investigate a Godot SurfaceView-compatible frame source before claiming FPS support on this device.
