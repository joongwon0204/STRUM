# Validation snapshot — 2026-11-10

## Automated checks

- Debug APK assembled with Gradle 8.11.1 / AGP 8.9.1 / Kotlin 2.0.21 / compileSdk 35.
- v0.2.0: 18 JVM unit tests passed: WAV PCM/header (1), ellipse geometry including the paper-formula grid (4), waveform/signed phase/IDFT/invalid-input cases (6), full synthetic stereo pipeline at three delay offsets (1), calibration acceptance/rejection/recovery (4), pinned C++ frontend and impulse comparisons (2).
- Android lint completed.

## Initial v0.1.0 Android emulator smoke check

- Android 16 / API 36, Google arm64 emulator; no physical acoustic input.
- App launch, microphone permission, foreground recording, manual label start/end, stop/save were exercised.
- A 49.2053-second, stereo, 48 kHz session contained 2,361,856 WAV frames and 4,613 matching frame records. WAV / CSV / final metadata frame counts agreed, complete=true, error=null. Every frame record included an AudioTimestamp.
- ZIP export through the Android document picker completed. All 7 exported files matched the saved originals byte-for-byte; ZIP CRC validation passed. The normal session writer queue peaked at 14 / 2,048 pending packets.
- Empty/identical stereo input produced no 2D positions, as expected.
- Queue overflow was exercised in an earlier run and marked complete=false; source samples were preserved to the extent written. Capture/DSP thread priority, IMU rate and queue headroom were then adjusted and the normal 49-second run completed.
- Raw acquisition / DSP / file I/O timing from this emulator does not establish target-phone accuracy, no-loss hardware capture, or end-to-end interaction latency.

## Pending on Galaxy S24+

Independent microphone channels, actual output speaker mapping, per-tone frequency response, bypass of unwanted audio processing, LOS calibration under real multipath, measured geometry, actual hand traces and ground truth error, hardware timestamp continuity, stable DSP budget and longer recordings. Handheld motion compensation is not implemented.

## v0.2.0 audit

See [AUDIT_2026-11-10.md](AUDIT_2026-11-10.md). The frontend alignment, baseline calibration rejection, direct paper coordinate formula, metadata parameters and schema-v2 calibration logging have been updated. The earlier v0.1.0 recording above remains evidence for that version only.

### v0.2.0 emulator recording

- Android 16 / API 36 emulator, simulated input without a useful transmitted acoustic reflection.
- Baseline calibration was rejected on both channels with zero valid tones; the UI displayed the failure and kept raw capture running.
- Stop on leaving the foreground completed cleanly. The 7.0507-second recording had 338,432 WAV frames and 661 matching frame records, each with an AudioTimestamp.
- `metadata.json` recorded schema_version=2, app_version=0.2.0, complete=true. All 8 session files were present, including channel-specific `calibration.csv` rejection reasons. The session inspection tool passed WAV/CSV/metadata consistency and separately reported the rejected baseline.
- This is a software failure-path smoke check; no physical 2D accuracy or hardware continuity was validated.

## v0.3.0 S24+ debugging

21 JVM tests passed, including the new phone-response and duplicate-channel regressions. The supplied 54.66-second WAV was replayed through production DSP: four strong baselines became READY, the weak baseline remained REJECTED, and zero 2D positions were generated from duplicate channels. Actual SM-S926N route comparisons and the repeatable 8-tone/right-output CAMCORDER setting are recorded in [S24_DIAGNOSIS_2026-11-10.md](S24_DIAGNOSIS_2026-11-10.md).

## v0.3.0 normal collection screen on S24+

After applying the tested preset, the regular MainActivity start button was exercised on SM-S926N. The active screen displayed `기준 신호 확보` and 8/8 baseline tones on both channels. Session `2026-11-10T09-55-57.583159Z-654efa3b` captured 6.92 seconds of 48 kHz stereo CAMCORDER audio (332,160 frames). Both channels entered READY at frame 71,680; coherence was 0.8952 and 0.9927. Two of 648 full blocks contained identical stereo samples during startup; the channels were distinct thereafter.

Sending the app to the background stopped capture and completed the session without an error. The inspection tool verified matching WAV, CSV and final metadata frame counts. DSP processing averaged 1.150 ms, with p95 1.664 ms and maximum 5.481 ms, against a 10.667 ms block duration. The app was reopened with recording stopped. This verifies normal-screen relative baseline acquisition and software file consistency for this short run. Measured geometry was absent: absolute-calibrated blocks and 2D estimates were both zero. Hardware continuity and hand-tracking accuracy were not established by this check. Raw recordings remain outside the repository.


## Guided microphone and hand-motion check

The new debug-only guide screen was built and linted, installed on SM-S926N, opened from the normal collector and visually checked. The user started the test on the phone. The full 60-second instruction sequence completed in session `2026-11-10T10-04-35.315731Z-c0c6abd7`. All 11 phase begin/end pairs and the protocol-complete marker were present. The file contained 2,883,584 stereo frames (60.0747 s); WAV/CSV/metadata counts agreed and complete=true, error=null. Baseline tones were 7/8 and 8/8. Software inspection found no 2D positions; geometry and mapping verification remained unset.

Relative to the preceding quiet window, top-cover instructions changed carrier power by +10.07/+8.17 dB on ch0 and -0.004/+0.357 dB on ch1. Bottom-cover instructions changed ch1 by +4.90/+9.36 dB and ch0 by +0.227/-1.387 dB. An independent Hann-window FFT of the original WAV's 17.48–19.97 kHz band agreed within 0.10 dB. These are selective, repeated signal changes, but they were increases rather than attenuation; the conservative attenuation-candidate algorithm returned no candidate. The observed association suggests top→ch0 and bottom→ch1 as hypotheses, not verified raw microphone mapping. Gyroscope p95 reached 0.100 and 0.145 rad/s in the bottom-cover windows, so contact-induced phone movement is a confound.

During the hand-motion instruction, median consecutive-block complex carrier-difference power was +4.63/+2.21 dB on ch0/ch1 versus the prior quiet window, and +4.51/+2.70 dB versus the following quiet window. Gyroscope p95 was 0.00299 rad/s in this window, close to the quiet windows. This supports an association with the instructed motion if the user followed the guide; it does not validate a hand detector, bistatic path estimate or 2D accuracy. The operator subsequently reported moving the hand towards and away from the phone repeatedly during the final motion instruction. Individual turnaround times and repetitions were not independently measured, and this reply did not explicitly confirm every microphone-cover action. Physical action adherence remains an operator report, separate from instruction events.

All 5,632 frame records included hardware timestamps with no timestamp/frame regressions. The endpoint timestamp rate was 48,000.19 Hz; hardware continuity was not thereby established. A single output underrun was already present in the first device report and did not increase thereafter. One of 2,883,584 ch0 samples was near saturation (absolute PCM >=32760), none on ch1. DSP mean/p95/max was 1.202/1.513/9.387 ms against a 10.667 ms block duration. Raw audio stays outside the repository. See [protocol and analysis method](GUIDED_CHECK.md).


## Measured geometry replay

The operator confirmed A/B/C/D = 4.9/3.1/5.4/15.8 cm. Converted external-aperture geometry is mic0=(-0.005,0.158) m and mic1=(-0.023,0) m relative to the lower speaker aperture, under the provisional top→ch0/bottom→ch1 and right→lower-speaker assumptions. These assumptions remain unverified; offline `mapping_argument=true` was used to exercise the coordinate solver, not to attest to physical verification.

Production-DSP replay of the 60.0747-second guided recording reached READY and generated 729 coordinate frames out of 5,632 total blocks. In the motion window trimmed by 1.25 s at the start and 0.25 s at the end, 309 of 989 frames had coordinates. Coordinates also occurred during quiet instructions. Motion-window x ranged 8.6–348.4 mm and y ranged -263.8–287.9 mm, with missing intervals; these numbers do not establish a correct hand trajectory or accuracy.

A second offline experiment inserted a hypothetical recalibration event at frame 1,828,864 (the start of `quiet_motion_before`) in a separate analysis copy, leaving the original files unchanged. Both channels reacquired READY at frame 1,900,544 with 8/8 baseline tones. Some subsequent quiet-window false estimates decreased, but the hand trace remained sparse and unstable. This is a diagnostic comparison, not a calibration event that actually occurred on the device.


## 16-tone right-output follow-up

After the operator reconnected the phone, a four-second CAMCORDER/stereo/right-output/amplitude-0.2 probe used 16 tones on SM-S926N. Session `2026-11-10T11-57-12.706373Z-34027061` reported READY, distinct sampled stereo reports after startup, baseline tones 12/16 and 15/16, and baseline coherence 0.71336/0.74123. This establishes acquisition for these conditions only, not improved tracking accuracy over eight tones. Measured coordinates (-5,158),(-23,0) mm were saved through the app's preferences API; physical_mapping_verified remained false. The 16-tone setting was selected for a subsequent motion-only capture.


## v0.4.0 ch1 relative 1D mode

The operator reported that the ch1 path diagnostic followed motion more convincingly below the phone and requested 1D validation first. The default collector now selects relative 1D/channel 1, with a numeric signed displacement, time trace, manual zero button, continuity warnings and the existing selected-channel path diagnostic when its calibration is available. Stereo raw capture remains enabled. Relative displacement integrates only selected-channel phase path change/2; coarse path corrections never modify that accumulator. Absolute diagnostic failure cannot block an adequately powered relative baseline. Two-dimensional output is disabled for a 1D session.

All 28 JVM tests passed; debug APK assembly and Android lint passed. Seven new tests cover signed half-path conversion, independence from coarse corrections, lost-signal/frame handling, zero/recalibration, unavailable mono channel selection, an incoherent absolute profile with a valid relative baseline, and production-DSP channel-1 operation with silent channel 0. Production-DSP comparisons additionally verify identical relative results with and without optional absolute diagnostics.

A temporary read-only Android 16 emulator was used for screen/layout and no-signal lifecycle checks. It displayed the default ch1 1D controls and waiting trace. With ineffective acoustic input, baseline state was REJECTED and no relative displacement or 2D position was fabricated. A 48.064-second, stereo session contained 2,307,072 frames with matching WAV/CSV/metadata counts, complete=true and error=null; all 4,506 frame records had hardware timestamps. The visible zero button produced one `one_d_zero` event; leaving the foreground stopped and saved the session. Schema 4, app 0.4.0, tracking_mode=relative_1d and one_d_channel=1 were recorded. Emulator processing times are not S24+ performance evidence. The last absolute/relative calibration-separation revision is covered by the JVM tests; the no-geometry emulator path is unchanged by that revision.

The 20-second S24+ recording from the prior version was also replayed in 1D mode: 1,741 valid phase blocks, no continuity-warning blocks and no 2D positions. This was the operator-confirmed right-side 10–25cm motion, not the newly requested below-phone ruler test, and is not evidence of accurate 1D range or displacement. During that earlier 2D replay, coordinates instead clustered near x=5–20mm; absolute tracking remains unvalidated.

The physical S24+ was initially disconnected from ADB during the software checks. A later reconnection and ADB-server restart restored access; installation and the target-device smoke check are recorded below. The below-phone 5cm/10cm accuracy test remains pending. The emulator was stopped after inspection. See [1D procedure](ONE_D.md).


### v0.4.0 installation and collection on S24+

After the operator reported USB reconnection and unlocking, macOS enumerated SAMSUNG_Android while ADB initially returned an empty device list. Restarting the ADB server restored the SM-S926N transport; no phone settings or Samsung drivers were changed. The previous session was confirmed saved before replacing the APK.

App 0.4.0 was installed and the regular collector opened with **1D 상대 이동 / ch1** selected. A short foreground run displayed a live relative-displacement number, time trace, ch1 baseline 16/16 tones, and the optional path/path-half diagnostic. It was then stopped by leaving the foreground. Session `2026-11-10T12-51-39.617969Z-278cb9c6` contained 275,520 stereo frames (5.740 s), 539 frame records including a final partial block, 538 hardware timestamps, and matching WAV/CSV/metadata counts. Metadata recorded schema 4, relative_1d, channel 1, relative_1d_with_path_diagnostic, complete=true and error=null. Baseline reached READY; 397 blocks had valid 1D estimates and none had continuity warnings. The partial block did not repeat its preceding 1D delta. No 2D positions were generated.

DSP mean/p95/max was 2.264/4.211/19.981 ms against a 10.667 ms block duration, so this is not a guaranteed deadline/latency result. The final observed relative value was -2.31 mm; no independently measured hand movement was performed, so it is not an accuracy or stationary-drift measurement. The app was reopened after capture stopped, ready for the operator's below-phone 5cm/10cm ruler comparison. Raw audio remains outside the repository.


### Operator acceptance of below-phone 1D motion

After installation and the requested ruler-comparison procedure, the operator reported that the relative 1D result was nearly accurate and considered this functionality free of apparent errors. Treat the current implementation as the accepted functional baseline for a stationary phone, selected channel ch1, and towards/away motion below the phone. This is an operator-reported functional pass, separate from the automated tests and installation smoke check above.

The reply did not include individual 5cm/10cm readings, repetitions or a numerical error distribution; it must not be reported as a measured zero-error result. Acceptance of this 1D condition does not validate the earlier right-side 2D trajectory. Preserve this implementation as the reference when collecting labelled recordings or evaluating later tracking changes.


### v0.4.2 output policy and Dolby comparison

All 31 JVM tests passed; debug assembly and lint completed (no lint errors, six localization/unused-resource warnings). Installed over Wi-Fi on SM-S926N/API 36. Runtime no-audio checks confirmed NEVER/AUTO attributes 1/0, with canBeSpatialized=false for both stereo tracks. Capture and speaker audit metadata now record the app's spatialization request separately from framework capability/state. The operator still heard both speakers with NEVER, then reported only one after turning Samsung Dolby off. This is an audible operator comparison, not proof of high-frequency isolation or 2D accuracy. Samsung's user-configured per-app sound profile is documented but has not yet been configured/verified for STRUM. See [speaker-output procedure and observations](SPEAKER_OUTPUT_CHECK.md).
