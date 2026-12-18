# TV-3 verification

Development APK verified here: SHA-256
`8ef8f2c3af5cedec4dbfa86213fae44f8b7c3be092ad770f4ce72c40314d73d4`.

## Emulator matrix

Both AVDs were Android TV x86 images with 1 GB RAM, run headless at 1920×1080:

- `tv3api24`: Android 7.0, API 24
- `tv3api28`: Android 9, API 28

The physical phone visible as offline in `adb devices` was not touched.

## LaunchTrust

Raw command output: `api24-trust.txt`, `api28-trust-shell.txt`,
`api28-shell-prefs.txt` and `api28-attacker-prefs.txt`.

| API | Third-party app with `--ez skip true` | adb shell uid 2000 with `force-stop` then `--ez skip true` |
|---|---|---|
| 24 | Ignored: Setup stayed open; `setup_done` absent | Honoured: Setup finished and `setup_done=true` |
| 28 | Ignored: Setup stayed open; `setup_done` absent | Honoured: Setup finished and `setup_done=true` |

The private XML was read with `adb root` only as test evidence on the disposable emulators;
`adbd` was returned to uid 2000 afterwards.

`api28-deterministic-reinstall.txt` repeats `pm clear -> force-stop -> am start SetupActivity`
without extras three times. Every repetition deterministically resumed `SetupActivity` at the
initial state.

## Cold start and memory, API 24, 1920×1080 / 1 GB

Primary controlled log: `api24-alternating-measurements.txt`. In the same emulator boot, the two
builds were alternated three times (`candidate, baseline` per pair); each run used `am force-stop`,
`am start -W ...MainActivity`, then `dumpsys meminfo` after 8 s. Representative full dumps from the
middle pair are `api24-baseline-meminfo-full.txt` and `api24-tv3-meminfo-full.txt`.

| Metric (median of 3 alternating runs) | 2.5.0 baseline | TV-3 | Difference |
|---|---:|---:|---:|
| `ThisTime` cold start | 2,690 ms | 1,968 ms | −722 ms (−26.8%) |
| Total PSS after 8 s | 44,277 kB | 42,729 kB | −1,548 kB (−3.5%) |
| Private dirty after 8 s | 36,400 kB | 34,908 kB | −1,492 kB (−4.1%) |
| Native private dirty after 8 s | 7,200 kB | 7,532 kB | +332 kB (+4.6%) |

Earlier separate-pass logs are kept as `api24-baseline-measurements.txt` and
`api24-tv3-measurements.txt`; they produced much noisier cold-start numbers (about 4.1 s median for
both builds). Treat the startup result as emulator evidence of improvement, not as proof of the
ambitious 1.8–2.5 s target on real boxes. The memory improvement is consistent in private dirty but
modest at the 8 s sampling point, not the aspirational 25–35 MB target.

## API 28 memory cross-check

`api28-memory-comparison.txt` compares the same AVD/settings after a cold start and 30 s idle.
Private dirty was 38,556 kB (TV-3) vs 40,520 kB (baseline), with native private dirty
32,548 kB vs 35,684 kB. Total PSS is noisy on API 28 because shared/clean graphics and code
mappings are large; the private-dirty rows are the meaningful comparison there.

## Screenshots

- `api24-home.png` — API 24 Home populated after the asynchronous startup path
- `api28-home.png` — API 28 Home populated after the same path

Both screenshots were downscaled only for repository size; no private location or account data is
visible.
