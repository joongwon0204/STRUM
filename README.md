# STRUM

**Strum Tracking via Reflected Ultrasound on Mobiles**

A Fall 2026 course project for **Mobile Computing and Its Applications** at **Seoul National University**, by JoongWon Shin.

STRUM proposes a virtual guitar interface that uses a single smartphone: one hand selects chords on the touchscreen while the other performs mid-air strumming gestures. The proposed system uses acoustic reflections to track hand motion and recognize strum occurrence, direction, and relative intensity.

## Project status

The current repository contains the **project proposal and design assets**. Android prototyping, dataset collection, and model training are planned work.

## Proposed pipeline

1. Transmit multi-frequency acoustic signals through the phone's speaker and record hand reflections with its microphones.
2. Apply LLAP-based signal processing to estimate 2D hand trajectories.
3. Recognize strums and estimate direction and relative intensity from sliding-window trajectories.
4. Combine the recognized gestures with touchscreen chord selection to play guitar sounds.

The target device is a **Galaxy S24+ (Android)**. The proposal also covers device-motion compensation, multipath mitigation, and model optimization for on-device inference.

## Documents and figures

- [Project proposal](<STRUM-Strum Tracking via Reflected Ultrasound on Mobiles.pdf>)
- [System architecture](pictures/system_arch.pdf)
- [Teaser figure](pictures/STRUM_teaser.pdf)
- [Editable figure slides](pictures/pictures.pptx)
- [Pictogram asset](pictures/teaser_pictogram_transparent.png)

## Related work

The proposed acoustic tracking pipeline builds on [LLAP: Device-Free Gesture Tracking Using Acoustic Signals](https://doi.org/10.1145/2973750.2973764). Its [public implementation](https://github.com/Samsonsjarkal/LLAP) is referenced in the implementation plan. Full references are included in the proposal.
