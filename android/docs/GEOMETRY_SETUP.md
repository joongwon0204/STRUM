# Measuring an external-aperture geometry draft on S24+

Use the actual handset without its case, viewed screen-up with the USB connector pointing down. Identify the upper microphone, the lower microphone between the SIM tray and USB connector, and the lower speaker slit. These aperture descriptions follow the S24+ layout in [Samsung's user guide, pp. 7–8](https://downloadcenter.samsung.com/content/UM/202409/20240924171011896/SM-S92X_UG_EU_UU_Eng_Rev.1.3_240912.pdf), which covers SM-S926B variants; the operator must check the SM-S926N in hand. The second upper opening is an air vent, and the rear-camera microphone is separate.

Measure in millimetres to aperture centres using a shared physical left-body edge:

| Value | Measurement |
| --- | --- |
| A | Horizontal distance from the left edge to the upper microphone centre |
| B | Horizontal distance from the left edge to the lower microphone centre |
| C | Horizontal distance from the left edge to the lower speaker slit centre |
| D | Vertical separation of the upper and lower microphone centres, not their diagonal distance |

For an initial planar draft, set the lower speaker aperture centre to (0,0), +x to the right of the screen, and +y towards the top. Treat the lower microphone and speaker apertures as sharing the same longitudinal station on the lower end face. If they do not, measure their vertical offset separately. Under the provisional upper→ch0/lower→ch1 mapping:

```text
mic0_mm = (A - C, D)
mic1_mm = (B - C, 0)
```

Divide by 1,000 to obtain the Geometry input in metres. The app's input boxes themselves accept millimetres. If the logical channel order or emitting speaker differs, reassign the measured points and origin before use.

This is a measured external-aperture approximation. It does not measure the internal acoustic centres, model 3D offsets, establish single-speaker ultrasonic emission, or verify microphone-channel mixing. The observed cover responses and vendor configuration support a candidate mapping but do not establish it. Recording measurement values must not automatically check the app's physical verification box. An offline replay may explicitly assume this geometry to exercise the solver, but its resulting trajectory is not accuracy ground truth.

The user supplied A/B/C/D = 4.9/3.1/5.4/15.8 and explicitly confirmed these are centimetres: 49/31/54/158 mm. Under the provisional mapping above, the aperture coordinates are mic0=(-5,158) mm and mic1=(-23,0) mm. The measured profile and unverified assumptions are stored in [the device geometry draft](../config/s24-sm-s926n-geometry.json). The operator reported repeated towards/away hand motion during the final guided motion window; turnaround times and every occlusion action remain unmeasured.


Replay CSVs include x/y, per-channel delta path, path, coarse path, selected-tone count and the explicit mapping argument. `mapping_argument=true` means the replay caller supplied that assumption; it is not a physical verification performed by the utility. `absolute_calibrated` is the DSP's delay-calibration state under the supplied geometry and does not establish coordinate accuracy.
