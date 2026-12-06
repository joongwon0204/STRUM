# LLAP implementation provenance and limits

Primary references:

- Paper: Wei Wang, Alex X. Liu, Ke Sun, *Device-Free Gesture Tracking Using Acoustic Signals*, MobiCom 2016, DOI [10.1145/2973750.2973764](https://doi.org/10.1145/2973750.2973764).
- [Author-hosted paper](https://samsonsjarkal.github.io/KeSun/files/mobicom16_ultrasound.pdf), sections 3–4, Algorithm 2.
- [Public iOS implementation](https://github.com/Samsonsjarkal/LLAP), pinned revision `2e759a52a9a038ecec1386d3dca85671a054efe1`.
- [Separate Android 1D port](https://github.com/MangoForest/LLAP), inspected revision `8a561299c8e41f80b7ea532a553d90cc87d1a04c`. Its RangeFinder is used as an independently compiled numeric reference, not as the Android I/O backend.
- Original files `llap/Control/RangeFinder.h`, `RangeFinder.cpp`, `AudioController.h`. Unmodified RangeFinder copies and MIT license are kept under `third_party/llap/`.

## What is reproduced in this implementation

1. Simultaneous unmodulated, equally spaced CW tones, at 48 kHz.
2. Coherent mixing with cos and -sin, decimation 16, 17-point moving sums.
3. Public RangeFinder-style local extrema / DC estimation (LEVD variant).
4. Within-block phase unwrap, conversion using c/f, multi-frequency linear regression, rejection of tones with above-mean fitting residual.
5. Paper section 4: IDFT across frequencies to estimate coarse *total acoustic path*; static LOS reference to remove audio startup delay; fine path change integration and EMA corrections; two speaker-hand-microphone ellipses for 2D position.

## Explicit differences / engineering choices

- The public source is a 1D iOS example. Its public default is **8 tones starting at 17,500 Hz with 350 Hz spacing**, so its last tone is **19,950 Hz** (the repository README's frequency description is not the exact configured upper bound). The paper uses **N=16**, spacing 350 Hz; this app's 16-tone preset starts at 17,500 Hz and ends at 22,750 Hz.
- The paper describes a three-section CIC. The actual public `GetBaseBand` uses an initial sum of 16 samples and **four** unnormalised length-17 sliding sums. This app follows the released four-sum code structure and power/peak constants. Each sum uses the previous 17 samples and excludes the current sample, matching the released window alignment. A compiled Android C++ impulse response and same-PCM I/Q fixture check this alignment across blocks. Float64 vs float32 arithmetic still differs; this is not a bit-for-bit binary port.
- Scalar Double arithmetic replaces Apple vDSP. The app uses Kotlin worker threads / AudioRecord / AudioTrack, not LLAP's NDK Android engine or Oboe. Runtime and latency must be measured on target hardware.
- The oscillator is continuous across blocks using a 960-sample periodic table; partial platform reads/writes do not reset phase.
- Initial static LOS baseline uses 0.5 seconds startup settling plus ~1 second averaging, with no moving hand. Afterwards public-code-style LEVD updates the background center. Baseline acquisition is an engineering addition; do not calibrate with a hand near the speaker. A baseline is rejected if fewer than half the tones exceed the released power threshold. If measured geometry is supplied, absolute calibration also requires amplitude-aware profile coherence >= 0.55. With no geometry, only relative background calibration is performed; no absolute offset is reported. Failed calibration keeps raw collection running and bars 2D estimation until explicit recalibration succeeds. These quality gates are our engineering choices, not reported LLAP constants.
- Hardware time offset is estimated per capture channel by comparing the static IDFT peak with the measured speaker-microphone distance. Subtracting that path offset is equivalent to a reference time shift modulo c/spacing. This assumes the static vector is LOS-dominated; it does not remove arbitrary nonlinear hardware response or nearby multipath.
- IDFT is zero-padded to 256 evaluation bins. This interpolates the delay profile; **it does not improve the physical bandwidth-limited resolution**. N=16 has approximately 6.13 cm path resolution at 20°C; N=8 is approximately 12.26 cm. Fine relative tracking comes from phase, not bin spacing.
- Delay-profile coherence threshold **0.55**, coarse correction weight **0.02**, 15 cm coarse/phase inconsistency gate, and >=2 selected tones are provisional tuning parameters, not values verified as identical to the paper. They are collected in `LlapParameters` and recorded in session metadata.
- For exactly collinear paper geometry, the 2D solver uses paper Eq. (6) directly. For other measured planar microphone positions it uses numerical ellipse intersection. It selects the x>0 workspace branch; general layouts with multiple initial intersections are rejected rather than selected arbitrarily. It rejects impossible paths / intersections with >2 mm model residual. This residual is internal geometric consistency, **not measured tracking accuracy**.
- `delta_path_m` is **total bistatic path change**. The public 1D demo divides path change by two to display collinear hand range, and applies a display adjustment in AudioController; neither factor is applied to 2D paths here.
- Independent microphone mapping and single-speaker output are user-verified preconditions. Stereo requests alone do not prove them. Identical stereo blocks are barred from 2D display; reported microphone mappings are logged. Acoustic quality and OS processing still need physical verification.
- The phone is assumed stationary. IMU is logged but is not used for motion compensation. No classification model, quantization, pruning or guitar audio engine is included yet.

## What the automated tests establish

Pinned C++ impulse and same-PCM I/Q agreement; rejection of empty / dead-channel / incoherent baselines and recovery via recalibration; paper Eq. (6) on a workspace grid; IDFT sign and path mapping on constructed coherent signals; absence of a position under silence / mono; path-vs-half-range scaling under a synthetic moving reflector; ellipse inversion on physical off-axis test cases; impossible geometry rejection; output-channel isolation; WAV byte order and final frame count. These tests do not establish S24+ microphone availability, real reflection SNR, real movement accuracy or low end-to-end latency.

A step-by-step source comparison and remaining discrepancies are recorded in [AUDIT_2026-11-10.md](AUDIT_2026-11-10.md).

## v0.3.0 physical-device correction

A supplied S24+ recording exposed an error in the v0.2.0 coherence normalisation. With unequal per-tone amplitudes, its theoretical upper bound was only 0.447–0.469, below the 0.55 threshold. v0.3.0 normalises the same IDFT peak by `(sum |B_k|)^2`, the attainable bound for the measured amplitudes. The peak location is unchanged. This score still does not prove LOS dominance or exclude multipath.

Bit-identical stereo blocks are now barred from 2D in the pure DSP core, even when user mapping verification is checked. Their status is visible independently of baseline calibration. Relative background calibration and absolute geometric calibration are separate; no microphone coordinates means no absolute 2D calibration. The successful experimental S24+ acquisition setting is documented in [S24_DIAGNOSIS_2026-11-10.md](S24_DIAGNOSIS_2026-11-10.md).


## v0.4.0 relative 1D mode

A selected-channel mode now integrates the signed total path change divided by two, matching the radial approximation used for the public scalar 1D display. It logs observed displacement, per-block validity and continuity separately from the absolute path diagnostic. Coarse IDFT/EMA estimates never alter the relative accumulator; optional geometry is used only for the selected-channel path diagnostic. Only the selected input channel must pass baseline acquisition. An invalid absolute delay profile does not prevent relative 1D acquisition. Dropped/weak blocks are not reconstructed; continuity loss remains flagged until zeroing. Source-channel identity, radial geometry and physical accuracy still require device testing. See [ONE_D.md](ONE_D.md).
