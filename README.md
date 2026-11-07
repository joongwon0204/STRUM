# STRUM

**Strum Tracking via Reflected Ultrasound on Mobiles**

A Fall 2026 course project for **Mobile Computing and Its Applications** at **Seoul National University**, by JoongWon Shin.

## Project proposal

[View PDF](<STRUM-Strum Tracking via Reflected Ultrasound on Mobiles.pdf>) · [Download PDF](<STRUM-Strum Tracking via Reflected Ultrasound on Mobiles.pdf?raw=1>)

![STRUM proposal - page 1 of 3](pictures/proposal/page-1.png)
![STRUM proposal - page 2 of 3](pictures/proposal/page-2.png)
![STRUM proposal - page 3 of 3](pictures/proposal/page-3.png)

STRUM proposes a virtual guitar interface that uses a single smartphone: one hand selects chords on the touchscreen while the other performs mid-air strumming gestures. The proposed system uses acoustic reflections to track hand motion and recognize strum occurrence, direction, and relative intensity.

## Project status

The current repository contains the **project proposal and design assets**. Android prototyping, dataset collection, and model training are planned work.

## Proposed pipeline

1. Transmit multi-frequency acoustic signals through the phone's speaker and record hand reflections with its microphones.
2. Apply LLAP-based signal processing to estimate 2D hand trajectories.
3. Recognize strums and estimate direction and relative intensity from sliding-window trajectories.
4. Combine the recognized gestures with touchscreen chord selection to play guitar sounds.

The target device is a **Galaxy S24+ (Android)**. The proposal also covers device-motion compensation, multipath mitigation, and model optimization for on-device inference.
