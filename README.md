# Wiggle 3D – in-camera wiggle GIFs for the Sony a6000

<p align="center">
  <img src="examples/wiggle-1.gif" width="49%" alt="Wiggle 3D example: friends at a table">
  <img src="examples/wiggle-2.gif" width="49%" alt="Wiggle 3D example: two people">
</p>
<p align="center"><i>Shot on a Sony a6000 with Wiggle 3D. The camera saved these GIFs as they are, with no editing on a PC. More in <a href="examples/">examples/</a>.</i></p>

Unofficial PlayMemories-style app (built for the OpenMemories / PMCA-RE platform).
Takes 2–6 shots while you slide the camera, lines them up on the subject and saves a looping GIF to the memory card.

**Current version: v0.8.** Works on a real a6000.

<details><summary>Changelog</summary>

- **v0.8**: settings bar for shutter, aperture, ISO, EV and focus mode, plus half-press autofocus with a green/red focus box
- **v0.7**: when the camera refuses a shot, shows why (card full / camera settings) and logs the camera settings
- **v0.6**: makes sure live view is running before each shot
- **v0.5**: in-app gallery
- **v0.4**: reads the new JPEGs straight from DCIM at 1/8 size (the camera gives apps only 24 MB of memory)
- **v0.2–0.3**: lower memory use
- **v0.1**: first version

</details>

## Install

1. Download `release/Wiggle3D-v0.8.apk`. On the camera: Menu → Setup → USB Connection → **MTP**. Charge the battery.
2. Connect USB and run:
   ```
   pmca-console install -f Wiggle3D-v0.8.apk
   ```
3. Open it: Menu → Application List → **Wiggle 3D**.

To remove it later, look under Menu → Application List → Application Management → Delete.

## Use

The bottom of the screen has a settings bar: **frames · interval · shutter · aperture · ISO · EV · focus**.

| Button | Ready screen |
|---|---|
| ◀ ▶ | pick a setting in the bar (highlighted in yellow) |
| Control wheel / ▲ ▼ | change the picked setting |
| Half-press | autofocus on the box: it turns **green** when focused, **red** if it can't focus |
| Shutter | start |
| Trash / Menu | exit (or cancel during shooting) |
| ▶ Play or centre button | open the gallery |

Shutter speed and aperture follow the mode dial, like in the normal camera: in **M** you can change both, in **S** only the shutter, and in **A** only the aperture.

**Gallery:** ◀ ▶ (or the control wheel) browse your saved wiggles, newest first. Trash and then the centre button deletes one. Play, Menu or a half-press of the shutter goes back to shooting.

1. Use a tripod and slider. Put the camera in **M mode**, so the exposure is the same in every shot. Focus with a half-press, or set focus to **MF** in the bar so it can't change between shots.
2. Put the subject inside the yellow box in the middle.
3. Press the shutter. After each shot you hear a beep and see **SLIDE >>>**. Slide the camera 1–2 cm (more for faraway scenes), then hold still before the next shot.
4. After the last shot the app builds the GIF (about 5–20 s) and plays it on the screen.
5. Shutter = make another one, Trash = exit.

GIFs are saved as `WIGGLE/WIG0001.GIF`, `WIG0002.GIF`, … in the root of the memory card. Your normal photos are saved as usual in DCIM, so you can also rebuild the GIF on a PC at full resolution with `wiggle.py`.

## If something goes wrong

Everything is logged to **`WIGGLE/LOG.TXT`** on the memory card. Send that file back along with what you saw on screen.

* **App freezes:** pull the battery. The camera boots normally.
* **"only X of N pictures found":** shoot in JPEG or RAW+JPEG. Make sure the card isn't full.
* **Subject doesn't stay still in the GIF:** the subject wasn't centred in the box, or the box also contained a lot of background. Get closer to the subject or use a plain background.
* **No beep:** the shutter sound still marks each shot. Watch the on-screen countdown.

## Build from source

Ubuntu 24.04:
```
sudo apt install aapt dalvik-exchange zipalign apksigner android-sdk-platform-23 openjdk-17-jdk
./build.sh
```
`stubs/` contains compile-only stand-ins for the Sony camera classes (signatures from ma1co/OpenMemories-Framework); they are not packaged, because the camera provides the real ones.

`test/DesktopTest.java` runs the alignment + GIF encoder on a PC:
```
javac -d out src/com/wiggle3d/app/Aligner.java src/com/wiggle3d/app/GifEncoder.java test/DesktopTest.java
java -cp out DesktopTest out.gif shot1.jpg shot2.jpg shot3.jpg shot4.jpg
```
