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

The Android app uses LLAP-style single-axis sensing on a Galaxy S24+. The user holds the phone in the left hand and makes a diagonal downstroke with the right hand. The app displays stroke detections and provides a guided protocol to collect positives and everyday non-strum motions. Labelled data can be used to fit and import a model for the same setup.

## Android app

Open [android/](android/) in Android Studio. See the [Android setup, collection and training instructions](android/README.md), [signal processing references](android/docs/LLAP.md), and [device validation history](android/docs/VALIDATION.md).
