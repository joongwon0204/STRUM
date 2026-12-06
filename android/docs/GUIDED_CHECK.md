# Guided microphone and motion check

This debug-build screen opens from **마이크·손 움직임 안내 테스트** in the collector. Recording starts only when the user presses its start button. It uses the tested CAMCORDER/stereo/right-output/8-tone/amplitude-0.2 configuration while retaining current media volume. It does not modify saved geometry or claim verified microphone mapping.

The 60-second protocol contains 11 instruction windows: quiet (6 s), top microphone covered (5 s), release (4 s), bottom covered (5 s), release (4 s), top covered again (5 s), release (4 s), bottom covered again (5 s), quiet (5 s), slow hand motion (12 s), quiet (5 s). Start/end events record observed capture-frame indices and BOOTTIME. Instruction times are not measured physical actions. Leaving the activity stops capture; a cancelled session does not receive the protocol-complete marker. An eight-second progress watchdog stops a stalled capture.

The top/bottom aperture descriptions were checked against Samsung's S24+ user guide, pp. 7–8: [official manual](https://downloadcenter.samsung.com/content/UM/202409/20240924171011896/SM-S92X_UG_EU_UU_Eng_Rev.1.3_240912.pdf). This guide covers SM-S926B variants; aperture locations on the actual SM-S926N must be checked by the operator. The top air vent is separate from the microphone, and a third microphone is near the rear cameras. The rear microphone is not occluded in this face-up protocol. A schematic is not a dimensional measurement or evidence of the current audio-channel mapping.

After retrieving the saved session:

```bash
python3 tools/inspect_session.py /path/to/session
python3 tools/analyze_guided_check.py /path/to/session --output /path/to/report.json
```

The analyzer trims the first 1.25 seconds and last 0.25 seconds of each instruction window. It reports median raw carrier I/Q power, consecutive-block complex difference power, selected tracking tones and available gyroscope statistics. Occlusion contrasts use their immediately preceding release/quiet window. A channel hypothesis requires at least 6 dB attenuation and 6 dB selectivity over the other channel in both repeats; these are diagnostic heuristics. Common-mode attenuation, inconsistent repeats and incomplete protocols produce no mapping candidate. Motion comparisons use quiet windows before and after motion separately. Identical inputs, phone motion, environmental changes and user timing must be considered before interpretation.

The tool never writes geometry or enables 2D. Selective occlusion can alter multipath and processed microphone mixing. Even a clear candidate requires confirmation, including the untested rear microphone and physical speaker route. Increased signal variation during the motion instruction does not by itself demonstrate a hand detector, accurate path change or a 2D trajectory.

Next, prepare a [measured external-aperture geometry draft](GEOMETRY_SETUP.md). Measured coordinates and verified audio routing are separate pieces of evidence.


## Motion-only follow-up

The debug collector also offers **손 움직임만 확인 (20초)**. It delivers `quiet_motion_before` (5 s), `hand_motion` (10 s), and `quiet_after` (5 s) with no microphone occlusion. This prevents the cover actions from intervening between initial calibration and the motion comparison. It starts only on the user's button press and records `guided_motion_v1` in the session note. It uses the visible tone preset (8 or 16), CAMCORDER/stereo/right output/amplitude 0.2, and saved geometry if supplied; physical mapping remains unverified and online 2D display stays disabled in this diagnostic screen.

The analyzer accepts both the original 11-phase sequence and this three-phase sequence. Compatibility was checked by comparing the original recording's motion statistics against an explicitly labelled analysis fixture containing its last three windows. This fixture is a parser check, not a new physical trial. APK assembly and lint passed after adding the new screen. Target-device evidence for this new protocol must be recorded separately.

For debug automation, `InputProbeInstrumentation` accepts `apply_geometry_mm` as four comma-separated values and an optional `apply_tones` value (8 or 16). It validates the geometry and commits the preference update using the app's own storage API, reports physical_mapping_verified=false, and does not play or record sound in this configuration operation.
