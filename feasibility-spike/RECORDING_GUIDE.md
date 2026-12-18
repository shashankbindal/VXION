# Recording guide: the 20 Phase 0 clips

Goal: 10 real + 10 replay clips, each a 3–8 s sideways sweep, so we can see whether `r_H^ROI` and `rho_s` separate the classes **before** locking Android constants. Only real recordings go into reported numbers; anything produced by `synth/` is stamped SYNTHETIC and refused by the evaluator unless `--allow-synthetic` is passed.

## What to record

| Count | Class (`label`) | Subject |
| --- | --- | --- |
| 10 | `real` | Textured 3-D household items (mug with print, sneaker, packaged food, plant pot, book on a stand, toy, ...). Vary lighting and distance. |
| 10 | `replay` | The same items shown on a laptop/phone screen (photo or video frame, screen at max brightness). Include: 3-4 oblique angles (screen tilted 20-45 degrees), 4-5 with **real desk objects visible around the screen**, at least 2 different screens (e.g. one OLED, one IPS). Optionally a printed photo or two. |

Keep the capture phone constant for all 20 (one `device`); the screens are the variable.

## How to record each clip

1. Phone **portrait**, rear camera, 1x zoom, **4:3 video** (1440x1080 with the VIXION recorder), 30 fps, **video stabilisation off** (OIS/EIS fight the gyro model), exposure and focus locked on the item. 16:9 video (1920x1080) is refused by the extractor: it is a crop of the sensor, so its field of view and ROI content differ from the app's full-sensor 480x640 analysis frame. Stock camera apps usually record 16:9; use the VIXION recorder.
2. Item/screen centred in the middle half of the frame (the ROI is x,y,w,h = 0.25, 0.25, 0.5, 0.5 of the frame).
3. Distance 25-40 cm. Hold still for a moment, then slide the whole phone **a short distance sideways over 3–8 s**, keeping it facing the item. Hold steady when you finish and end the recording. The slide clock starts after about 10 px of sideways movement after gyro compensation. The extractor finishes after the 3 s minimum when median gyro-compensated horizontal movement reaches 60 px at the analysis size, the recording ends, or 8 s elapse. If too few original keypoints survive to meet the tracking gates, it reports `lost_item_tracking`. For a capture with less than 3 s of slide time, it reports `sweep_incomplete`.
4. Record one slide per clip. End the recording at the end of the slide and keep the full file.
5. Optional but recommended sanity clips (not counted in the 20, do not put them in the manifest used for metrics): one rotation-only clip (pivot in place) and one static hold. Both must come out `gate_reason = insufficient_translation`.

## Gyro logging (optional, strongly recommended)

Without a gyro CSV the extractor falls back to a RANSAC global-rotation estimate and sets `rotation_source = "ransac_fallback"`; rows are flagged and the evaluator prints a warning because rotation and translation cannot be separated that way.

CSV format, header exactly `timestamp,wx,wy,wz`:

- `timestamp`: seconds, **0 = the moment video recording started**, strictly increasing
- `wx,wy,wz`: rad/s straight from Android `Sensor.TYPE_GYROSCOPE` (device frame). Use `--gyro-frame camera` only if you already converted to the OpenCV camera frame. Portrait/upright recordings only.

Start the logger and the video from the same tap; a few tens of ms of misalignment is tolerable. Minimal Kotlin logger:

```kotlin
sensorManager.registerListener(object : SensorEventListener {
    var t0 = -1L
    override fun onSensorChanged(e: SensorEvent) {
        if (t0 < 0) t0 = e.timestamp
        out.println("${(e.timestamp - t0) / 1e9},${e.values[0]},${e.values[1]},${e.values[2]}")
    }
    override fun onAccuracyChanged(s: Sensor?, a: Int) {}
}, sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE), SensorManager.SENSOR_DELAY_FASTEST)
```
(write `timestamp,wx,wy,wz` as the first line of `out`). Any third-party sensor-logger app also works if you rename its columns and convert time to seconds from start.

## Layout and manifest

```
clips/
  manifest.csv
  real_01.mp4   real_01.csv      # gyro CSV (leave the manifest `gyro` cell empty if none)
  replay_01.mp4 replay_01.csv
  ...
```

`manifest.csv` (paths relative to the manifest):

```
clip_id,video,gyro,label,device,scene,split
real_01,real_01.mp4,real_01.csv,real,pixelA,mug_print,calibration
replay_01,replay_01.mp4,replay_01.csv,replay,laptop_oled,mug_print_on_screen,calibration
```

- `label`: `real` or `replay`.
- `device`: the screen or phone the clip is of/with (e.g. the screen model for replays).
- `scene`: the physical item/background; **a scene must not appear in both splits** (the evaluator errors if it does). Prefer also holding out whole screens in `test`.
- `split`: `calibration` (weights/thresholds are tuned here only) or `test` (all reported numbers). Suggested 10 calibration / 10 test, balanced across classes.
- There is no `synthetic` column for real data; it defaults to false.

## Run

```
pip install -e .[test]
python fetch_model.py                                   # Depth Anything V2 Small, Apache-2.0
python extract_flow_depth.py --manifest clips/manifest.csv --model models/depth_anything_v2_small.onnx --out rows.jsonl
python evaluate_ablation.py --rows rows.jsonl --out-dir results/
```

The extractor area-resamples every frame to the app's 480x640 analysis frame and runs Depth Anything V2 at the app's 252x336 input (`--depth-short-side` changes it, for experiments only). Outputs in `results/`: `ablation.md` (the table), `ablation.json`, `scatter_rH_vs_rho.png`. Look at the scatter first: if real and replay do not separate, report that honestly; it is the Go/No-Go answer.

Synthetic smoke test of the whole toolchain: `python -m synth.make_dataset --out synthetic_data`, then the same two commands with `--manifest synthetic_data/manifest.csv` and `--allow-synthetic` on the evaluator (all outputs are prefixed `SYNTHETIC_`).

## Recording with the VIXION app

The Android app has a developer recorder that produces exactly this layout, with gyro logging, locked exposure/focus and stabilization requested off (the stock camera on phones like the Moto G86 Power has no toggle for it).

1. Install the debug APK. On the capture screen enable **Developer mode**, then **Open clip recorder**.
2. Choose label (`real`/`replay`), split, scene and device/screen name. Keep the phone portrait, 25-40 cm from the item, item inside the middle half of the frame.
3. Tap **Record**: the phone locks focus/exposure, records up to 12 s of 4:3 video and logs the gyro. Hold still briefly, make a short sideways slide over 3–8 s, then tap **Stop now**. The button is available after 4.5 s of total recording. Watch for a red warning: stabilization still on, not the main 1x camera, or a video that is not 4:3 each make the clips invalid for calibration.
4. Record the two sanity clips (rotation-only, static) with the dedicated buttons; they are written to `sanity_manifest.csv`, not `manifest.csv`. Extract them separately with `--manifest clips/sanity_manifest.csv`; their rows have no label, so they never reach the evaluator.
5. Pull everything:

```
adb pull /sdcard/Android/data/com.vixion/files/clips ./clips
```

`clips/camera_info.json` holds the focal length, sensor size, `lens_intrinsic_calibration` (if the phone reports it), `video_size_px` and `hfov_portrait_deg` (the app's own pinhole model; about 51.3 deg on the moto g86 power); always pass it with `--camera-info clips/camera_info.json` so the extractor uses the same intrinsics as the app instead of the 65-degree placeholder. Clips recorded with an earlier build (1920x1080) must be re-recorded. Per-clip entries record the stabilization values the camera actually reported and how the gyro was aligned to the video.
