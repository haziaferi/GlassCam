# GlassCam 4.3.103: the layout critique's Fix-first batch, implementation plan

**Goal:** fix the eight Fix-first findings of the 2026-11-21 layout critique on the 9 Pro. They are: readouts on the translucent scrims, the squeezed viewfinder, the ISO scale that reappears, the strip at 200% text, the recording timer, the picker's colour-only selection, the unlabelled converter fields, and the converter's undersized pickers.
**Approach:** this is one batch in the project's usual order:
- SPEC.md first: a row or clause per fix, each with a new `[S-nn]` tag (S-44 to S-51).
- For each tag, a `spec_check.py` check and a mutant that proves the check can fail.
- Then the code change, the build, and a walk on the 9 Pro that re-measures each finding.

The four visible choices are the owner's answers of 2026-11-21:
- strip and column backgrounds at #B3000000, drawer descriptions #CCFFFFFF;
- strip text capped at its 100% size;
- elapsed time shown in the info pill;
- a check mark plus lime for the selected picker value.

**Stack:** Java + XML Views + Data Binding, minSdk 30, AGP 8.13.2, Gradle 8.14.3. There are no unit tests: the gate is `tools/spec_check.py` with its mutant proof `tools/spec_check_mutants.py`, plus the build and a device walk.
**Spec:** `SPEC.md` (revision 4.3.102 → 4.3.103). The findings, the measurements and the evidence for each number are in `../critique/` (outside the repo): `record.txt`, `bounds.txt`, `contrast.txt`, `merged.txt`, and the shots in `shots/`.
**Carry out with:** `dev-engineering-suite:plan-runner`; tick each step as it is done.

## Applies to every task

- **SPEC before code.** Each task adds its SPEC clause with a new tag, the matching `check_Snn()` in `tools/spec_check.py` (using the file's existing helpers `read`, `jfile`, `layout`, `color`, `strings`, `method_body` and `need`), and one entry in `MUTANTS` in `tools/spec_check_mutants.py` that plants the defect back. A tag appears exactly once in SPEC.md, and spec_check enforces two-way tag↔check parity.
- **Gate commands, from the repo root:**
  - `python tools/spec_check.py`, which ends `N checks, 0 failing`;
  - `python tools/spec_check_mutants.py`, which prints one line per mutant and exits 0 when every mutant is killed.
- **Copy.** User-visible copy goes in `res/values/strings.xml` with an Italian row in `res/values-it/strings.xml` (T8). Every `textSize` in a layout stays `sp` (S-23).
- **Shared files.** No new colour literals in layouts: new colours are tokens in `res/values/colors.xml`. SPEC.md and the two gate files are touched by every task, so the tasks run in order (each "Depends on" the previous one for those files only).
- **Version.** One version for the batch: `versionCode 303`, `versionName '4.3.103'` (`app/build.gradle`), and SPEC.md's revision line to match (spec_check's revision check).
- **Device rules for the walk:**
  - daytime only;
  - check that the phone is free in a separate call from any device action;
  - pass `ANDROID_SERIAL=<the 9 Pro's serial>` on every call;
  - press HOME before `adb install`;
  - delete only the captures the walk made;
  - leave the 6T alone when its foreground app is not ours.

## Already failing before this plan

- None. `python tools/spec_check.py` gave `43 checks, 0 failing` and `python tools/purpose_map.py --check` gave `88 entries, 6 purposes, 0 problem(s)` on the 4.3.102 working tree (2026-11-21).
- The mutant proof was not re-run while writing this plan.

## Cases to watch

- **A short exposure must not flash the timer.** A 1/100 s photo must not switch the pill's clock to "0:00" and back. The pill shows elapsed time only once a capture has run for 1 s (Task 6).
- **The self-timer runs through the same counting state.** The pill counts it the same way, and it must not leave elapsed time on screen after the self-timer stops (Task 6).
- **The scale must not come back after a camera switch.** A module change or camera switch while the scale is open must leave neither the scale nor a stale observer behind (Task 3).
- **OpenGL preview mode** sizes its preview through `OpenGLPreview.setSize`, which also reads the display size. The walk measures that mode too (Task 2).
- **The preview view may not be laid out yet.** It can report 0 × 0 at the first `setRotation` call; the transform then falls back to the display size, which is today's behaviour (Task 2).
- **A picker value whose label starts with a symbol** (a flash glyph) still reads correctly with the ✓ prefix (Task 7).

## Decided

- **The batch branches from `main` (bd9b0d9, 4.3.101), not from 4.3.102** (owner, 2026-11-21).
  - The 4.3.102 work stays uncommitted and untouched in `GlassCam/` on `back-during-capture`.
  - This batch runs in its own git worktree, `GlassCam_fixed/GlassCam_critique`, on branch `critique-fixes`, with `local.properties` copied in.
  - The revision goes 4.3.101 → 4.3.103, and the decision log says 4.3.102 lands separately.
  - When 4.3.102 lands after this batch, it rebases onto 4.3.103 and becomes 4.3.104 (versionCode 304). Otherwise the phone would refuse it as a downgrade.
  - spec_check's tag numbers collide: both branches add tags after S-43 (4.3.102 owns S-43; this batch uses S-44..S-51). Whichever lands second renumbers if needed.
- **Base gate count.** On main the gate has 42 checks (S-43 is 4.3.102's). So the counts in each task's "Expected" line are one lower than written: Task 2 expects 43, and the whole plan ends at 50 checks.

---

### Task 0: Branch and version

**Files:** change `app/build.gradle`, `SPEC.md` (revision line)
**Depends on:** none
**Provides:** worktree `GlassCam_fixed/GlassCam_critique` on branch `critique-fixes` from `main`; revision 4.3.103 / versionCode 303

- [ ] `git -C GlassCam worktree add ../GlassCam_critique -b critique-fixes main`, then copy `GlassCam/local.properties` into it. Copy this plan in as well: it is uncommitted in `GlassCam/`.
- [ ] Set `versionCode 303`, `versionName '4.3.103'`, and SPEC.md's revision line to `**Revision 4.3.103 (versionCode 303), <date>.**`.
- [ ] Run `python tools/spec_check.py`. Expected: `42 checks, 0 failing`.

### Task 1: walk.py reads the right density and restores per phone

The critique found two tool gaps: `density()` ignores an override density, and `restore` writes the screen timeout saved for one phone onto whichever phone is attached.

**Files:** change `tools/critique/walk.py`
**Depends on:** Task 0
**Provides:** `parse_density(wm_output: str) -> int` (an "Override density" wins over "Physical density"; 480 when neither is present); `cmd_restore()` restores `screen_off_timeout` only when `state()["device"]` equals `adb get-serialno`, and otherwise prints `timeout not restored: saved for <serial>`

- [ ] Write the check as a one-liner: `python -c "import sys; sys.path.insert(0,'tools/critique'); import walk; assert walk.parse_density('Physical density: 480 Override density: 540') == 540; assert walk.parse_density('Physical density: 450') == 450; print('ok')"`. Expected before the change: `AttributeError: module 'walk' has no attribute 'parse_density'`.
- [ ] Add `parse_density`, make `density()` use it, and guard the timeout restore by serial.
- [ ] Run the one-liner again. Expected: `ok`.

### Task 2: The viewfinder is sized from its view, not the screen (S-44)

**Files:** change `app/src/main/java/glasscam/cam/previewpostprocessing/NormalPreview.java` (`setRotation`, lines 86-100) and `OpenGLPreview.java` (`setSize`, line 51); `SPEC.md` §4, new row C18; the gate files
**Depends on:** Task 1
**Provides:** `NormalPreview.setRotation(int width, int height, int rotation)` passes the TextureView's own `getWidth()` / `getHeight()` (landscape order) to `MatrixUtil.getTransFormMatrix`, falling back to `DisplayUtil.getDisplaySize()` only when the view reports 0. `OpenGLPreview.setSize` uses the same rule.

- [ ] **SPEC C18:** "The preview is sized from the preview view, not the screen: the transform maps the camera frame into the view's own width and height `[S-44]`. Until 4.3.103 it used the screen size (2412 px on the 9 Pro) for a 2316 px view, so the 4:3 frame was drawn 1440 × 1037 px (480 × 345.7 dp), 4.0% squeezed, with a 14 dp band on top (6T: 3.4%); critique 2026-11-21."
- [ ] **check_S44:** in `NormalPreview`, `method_body(..., "setRotation")` calls `getAutoFitTextureView().getWidth()`, and the call to `MatrixUtil.getTransFormMatrix` does not receive `displaySize` unguarded. The same rule applies to `OpenGLPreview`'s `setSize`.
- [ ] **Mutant S-44:** replace the view-size arguments with `(int)dispWidth,(int)dispHeight` taken from `displaySize`.
- [ ] Run `python tools/spec_check.py`. Expected: `44 checks, 0 failing`. Then run `python tools/spec_check_mutants.py`. Expected: the S-44 mutant reported killed, exit 0.

### Task 3: The ISO scale closes for good (S-45)

**Files:** change `app/src/main/java/glasscam/cam/ui/themenextgen/fragment/NextGenManualsFragment.java`; `SPEC.md` §4, new row C19; the gate files
**Depends on:** Task 2
**Provides:** `private void detachCurrentButton()`. It removes `selectedParameterObserver` from `currentButton.getParameter()`, calls `currentButton.SetActive(false)`, and sets `currentButton = null`. It is called from both places that drop the active button today:
- the second-tap close branch in `manualButtonClickListner` (lines 215-220);
- the reset in the camera-to-UI path (lines 119-122).

- [ ] **SPEC C19:** "Closing the value scale, or a module or camera change, detaches the strip button's observer `[S-45]`. Until 4.3.103 the observer stayed on the old parameter, so its next view-state event re-opened the scale with no strip item lit (shots 309, 310, 314, 316; critique 2026-11-21)."
- [ ] **check_S45:** `detachCurrentButton` contains `removeOnPropertyChangedCallback(selectedParameterObserver)` and `currentButton = null`. It is called in the close branch and in the reset. No other line assigns `currentButton = null`.
- [ ] **Mutant S-45:** delete the `removeOnPropertyChangedCallback` line from `detachCurrentButton`.
- [ ] Run both gate commands. Expected: `45 checks, 0 failing`, and the S-45 mutant killed.

### Task 4: Strip text keeps its designed size (S-46)

**Files:** change `app/src/main/java/glasscam/cam/ui/themenextgen/view/button/NextGenManualButton.java` (and `NextGenMfItem` if it does not inherit the setup); `SPEC.md` T8 (one clause) and C1; the gate files
**Depends on:** Task 3
**Provides:**
- `NextGenManualButton` sets `textViewHeader.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 22f)` and `textViewValue.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 9f)` at inflation. These are the layout's 22 sp and 9 sp, fixed at their 100% size.
- The value boxes keep their widths (25/38/43/17/16 dp).

- [ ] **SPEC T8 clause:** "The manual strip's glyph and value are capped at their 100% size in Java (owner, 4.3.103): the strip is a row of fixed slots, and at 200% system text its values were cut to '(A)…' and EV vanished `[S-46]`."
- [ ] **check_S46:** both `setTextSize(TypedValue.COMPLEX_UNIT_DIP` calls are present in the button's setup, and the layout still declares `22sp`/`9sp` (S-23 unchanged).
- [ ] **Mutant S-46:** remove the value's `setTextSize` call.
- [ ] Run both gate commands. Expected: `46 checks, 0 failing`, and the S-46 mutant killed.

### Task 5: Opaque enough to read over a bright scene (S-47)

**Files:** change `app/src/main/res/values/colors.xml` (new token `nextgen_control_scrim` = `#B3000000`; `nextgen_menu_secondary_text` `#99FFFFFF` → `#CCFFFFFF`), `res/drawable/halfroundtopcorners.xml` (both `#66000000` → `@color/nextgen_control_scrim`), and `res/layout/nextgen_cameraui_fragment.xml` (the four column holders at lines 137, 151, 176, 190: `@color/black_overlay` → `@color/nextgen_control_scrim`). `black_overlay` itself stays: shadows and the grid bar use it. Also `SPEC.md` §4, new row C20; the gate files
**Depends on:** Task 4
**Provides:** token `nextgen_control_scrim`

- [ ] **SPEC C20:** "Text and glyphs over the live preview sit on #B3000000 at least: the manual strip and the video-mode column holders `[S-47]`. Over a white scene white is then 8.59:1 and lime 4.86:1 (they were 2.85:1 and 1.61:1 on #66000000). The drawer's secondary text is #CCFFFFFF, 6.20:1 over a white scene (was 4.28:1). Owner, 2026-11-21."
- [ ] **check_S47:**
  - `color("nextgen_control_scrim") == "#B3000000"`;
  - `halfroundtopcorners.xml` contains no `#66000000`;
  - none of the four holder ids in `nextgen_cameraui_fragment.xml` uses `black_overlay` as background;
  - `color("nextgen_menu_secondary_text") == "#CCFFFFFF"`.
- [ ] **Mutant S-47:** set the strip drawable's colour back to `#66000000`.
- [ ] Run both gate commands. Expected: `47 checks, 0 failing`, and the S-47 mutant killed. Then run `python ../critique/contrast.py` and check the composited pairs it prints for the new values (strip 8.59:1, lime 4.86:1, descriptions 6.20:1).

### Task 6: Elapsed time moves into the info pill (S-48)

**Files:** change `app/src/main/java/glasscam/cam/ui/infooverlay/modelview/InfoOverlayModelView.java`, `app/src/main/java/glasscam/views/shutter/ShutterAnimationHandler.java`, and `ShutterButton.java` (lines 181-217); `SPEC.md` C6; the gate files
**Depends on:** Task 5
**Provides:**
- **Counting state.** `InfoOverlayModelView` keeps `private volatile long countingSince` (0 = not counting).
  - Set it to `SystemClock.elapsedRealtime()` on `video_recording_start`, `image_capture_start`, `continouse_capture_work_start` and `selftimerstart`.
  - Clear it on the matching stop states (`video_recording_stop`, `image_capture_stop`, `continouse_capture_work_stop`, `cont_capture_stop_while_notworking`, `selftimerstop`) and on `ON_PAUSE`.
- **The pill's text.** `private static String elapsed(long ms) -> String` formats `m:ss` below one hour and `h:mm:ss` from one hour. The looper (line 134) sets `infoOverlayModel.setTime(...)` to `elapsed(now - countingSince)` while counting and at least 1000 ms have passed, and to the clock otherwise.
- **The shutter.** `ShutterAnimationHandler` no longer draws a timer: the `drawTimer && shutteropentime` block (lines 333-363) and the `drawTimer(...)` calls in `ShutterButton` are removed.

- [ ] **SPEC C6, rewritten timer clause:** "While a recording, a long exposure, a series frame or the self-timer runs for 1 s or more, the pill's clock shows the elapsed time (m:ss), white on the pill's scrim, 8.59:1 `[S-48]`. The shutter shows only its stop state. Until 4.3.103 the elapsed time was drawn in #00FF00 on a grey band across the stop button, 2.80:1 at 12 sp, as m:ss:ms (owner, 2026-11-21)."
- [ ] **check_S48:**
  - `ShutterAnimationHandler.java` has no `drawText(shutteropentime`;
  - `InfoOverlayModelView.onCaptureStateChanged` names all four start states;
  - the looper calls `elapsed(`;
  - `elapsed` formats with no milliseconds.
- [ ] **Mutant S-48:** restore the `canvas.drawText(shutteropentime, ...)` line.
- [ ] Run both gate commands. Expected: `48 checks, 0 failing`, and the S-48 mutant killed.

### Task 7: The selected picker value carries a mark and a state (S-49)

**Files:** change `app/src/main/java/glasscam/cam/ui/themenextgen/adapter/NextGenSettingValuePickerAdapter.java` (`onBindViewHolder`, lines 76-92); `res/values/strings.xml` and `res/values-it/strings.xml` (new `picker_selected_mark` = `✓ `, marked `translatable="false"` in the default file only); `SPEC.md` D8; the gate files
**Depends on:** Task 6
**Provides:**
- **Selected row:** the text is `getString(R.string.picker_selected_mark) + label` in lime, and `holder.itemView.setSelected(true)`, so TalkBack says "selected".
- **Other rows:** the plain label in white, with `setSelected(false)`.
- **Title row (`ROW_TITLE`):** unchanged.

- [ ] **SPEC D8 clause:** "The selected value is marked by a ✓ before its label and by `setSelected`, besides the lime `[S-49]`. Lime against white alone is 1.77:1, colour alone (WCAG 1.4.1); critique 2026-11-21, owner."
- [ ] **check_S49:** `onBindViewHolder` contains `R.string.picker_selected_mark` and `setSelected(position == selected)`.
- [ ] **Mutant S-49:** drop the `setSelected` call.
- [ ] Run both gate commands. Expected: `49 checks, 0 failing`, and the S-49 mutant killed.

### Task 8: No empty Italian strings (S-50)

**Files:** change `app/src/main/res/values-it/strings.xml`. Fill the five empty entries; the English is in `values/strings.xml`:
- line 8, `blacklevel` = `Livello del nero:`
- line 16, `customrowsize` = `Dimensione riga personalizzata`
- line 74, `setting_horizont_description` = `Livella a due assi che mostra se l'immagine è dritta`
- line 119, `unknown_raw_add_manual_stuff` = `File RAW sconosciuto: inserisci a mano i valori mancanti`
- line 129, `setting_zsl_description` = `Tiene le immagini in memoria per uno scatto immediato. Non vale per il RAW, che deve essere spento`

Also `SPEC.md` L4 (the measure's "5 of them empty" becomes 0) and a new L5; the gate files.
**Depends on:** Task 7
**Provides:** —

- [ ] **SPEC L5:** "No Italian string is empty: an empty translation overrides the English and shows a blank label `[S-50]`. Until 4.3.103 five were, and two of them left the DNG converter's black-level and row-size fields unlabelled."
- [ ] **check_S50:** no `<string name="...">` element in `values-it/strings.xml` has empty text (parse with `xml_root`; `<string .../>` counts as empty).
- [ ] **Mutant S-50:** set `blacklevel` back to `<string name="blacklevel"></string>`.
- [ ] Run both gate commands. Expected: `50 checks, 0 failing`, and the S-50 mutant killed.

### Task 9: The converter's pickers meet 48 dp (S-51)

**Files:** change `app/src/main/res/layout/dngconvertingfragment.xml`: the four `<Spinner>` elements at lines 164, 185, 207 and 229 get `android:minHeight="48dp"`. Also `SPEC.md` T7 (new clause) and G6; the gate files.
**Depends on:** Task 8
**Provides:** —

- [ ] **SPEC T7 clause:** "Every Spinner declares a 48 dp minimum height `[S-51]`. The converter's four were 23 dp tall, and 'Output DNG''s 24 dp spacing circle reached CONVERTI IN DNG by 0.5 dp (WCAG 2.5.8; critique 2026-11-21)."
- [ ] **check_S51:** every `Spinner` element in every layout has `android:minHeight` ≥ `48dp`.
- [ ] **Mutant S-51:** remove the attribute from the `spinner_rawFormat` element.
- [ ] Run both gate commands. Expected: `51 checks, 0 failing`, and every mutant killed.

### Task 10: Build, lint, changelog

**Files:** change `MIGRATION_NOTES.md` (a 4.3.103 section, one paragraph per S-44..S-51) and `SPEC.md` §10 (a decision-log row: "2026-11-21 | 4.3.103: the layout critique's Fix-first batch | owner (four answers) | ../critique/record.txt")
**Depends on:** Task 9
**Provides:** `app/build/intermediates/apk/debug/GlassCam_debug_4.3.103.apk`

- [ ] Run `python tools/critique/walk.py build`. It runs spec_check and purpose_map first. Expected: `build exit=0`, with `EXIT=0` at the end of `tools/critique/logs/build.log`. If purpose_map fails, update `docs/purpose-map.json` to match.
- [ ] Run `gradlew.bat lintDebug --console=plain > tools/critique/logs/lint.log 2>&1` and read the exit code from the log's end. Expected: `BUILD SUCCESSFUL` (CI runs the same job).
- [ ] Run `python tools/spec_check_mutants.py`. Expected: every mutant killed, exit 0.

### Task 11: Walk on the 9 Pro and re-measure

**Files:** none in the repo. Shots go to `tools/critique/screenshots/` (gitignored); measurements go to `../critique/` (`bounds_dp.py` and `contrast.py` with the new shots added to their lists).
**Depends on:** Task 10
**Provides:** the evidence for the PR

- [ ] **Check the phone is free:** `adb -s <serial> shell dumpsys window | grep mCurrentFocus` shows the launcher, in a call of its own. Record `settings get system font_scale` and `wm density` before anything else.
- [ ] **Install:** HOME, then `python tools/critique/walk.py install` (ANDROID_SERIAL set), then launch.
- [ ] **Re-measure each fix.** Each check, with its expected result:
  - **Viewfinder:** `python ../critique/preview_rect.py 480 <shot>` on a Picture shot. Expected: the first lit row is 0 and the drawn height is 1080 px for a 1440 px width. Repeat in OpenGL mode.
  - **Stray scale:** open ISO, close it, then Pic → Picture, then the flash list, then Video. Expected: `nodes_px.py latest -a | grep -c "seekbar "` = 0 after each step.
  - **200% text:** set font scale 2.0, shoot. Expected: the strip shows "(A)…" nowhere, EV is present, and the item widths match the 100% shot. Restore the font scale.
  - **Strip contrast:** frame a bright white surface. Expected: the strip's white text samples at least 8:1.
  - **Timer:** record 3 s. Expected: the pill shows `0:01`…`0:03` beside REC and the disc shows no text. Repeat with a 1 s exposure, and check that a 1/100 s photo leaves the clock in place.
  - **Picker:** open Riduzione rumore. Expected: "✓ Veloce" in lime, and the dump's node shows `selected="true"`.
  - **Converter:** Expected: all five fields labelled in Italian, and the four spinners at least 48 dp tall in `bounds.txt`.
- [ ] **Clean up:** delete the walk's captures (a before/after listing of `DCIM/GlassCam` and `Documents/GlassCam`), then `walk.py restore` (Task 1 makes it safe), then HOME. Then check that `font_scale` and `wm density` read back as recorded.

## Proof for the whole plan

- `python tools/spec_check.py` prints `51 checks, 0 failing`. `python tools/spec_check_mutants.py` kills every mutant.
- `python tools/critique/walk.py build` gives `build exit=0`, and `lintDebug` passes.
- Every Task 11 measurement shows its expected value on the 9 Pro.
- The PR's CI (gates + build) is green.
- Pushing and opening the PR follow the repo's rule: PR to `main`, rebase merge, on the owner's go.

## Progress

- Run started 2026-11-21 in worktree `GlassCam_fixed/GlassCam_critique`, branch `critique-fixes`, start commit bd9b0d9 (origin/main; local `main` was behind at fdc3772). Inline mode. Changes left uncommitted (no commit asked for).
- Task 0: done — uncommitted — `python tools/spec_check.py` → `42 checks, 0 failing`
- Task 1: done — uncommitted — parse_density one-liner → `ok` (failed first with `AttributeError: ... no attribute 'parse_density'`)
- Task 2: done — uncommitted — spec_check → `43 checks, 0 failing` (S-44 failed first). OpenGL mode left unchanged: shot 256 measured drawn at full height. setRotation posts the transform until the view is laid out.
- Task 3: done — uncommitted — spec_check → `44 checks, 0 failing` (S-45 failed first). detachCurrentButton also replaces the no-values path and the Hidden view state; onStopTrackingTouch got a null guard.
- Task 4: done — uncommitted — spec_check → `45 checks, 0 failing` (S-46 failed first). Cap set in NextGenManualButton.bind (NextGenMfItem inherits it).
- Mutant proof deferred to Task 10 (one run covers every new tag).
- Task 5: done — uncommitted — spec_check → `46 checks, 0 failing` (S-47 failed first). New token nextgen_control_scrim; the four holders and the strip drawable use it.
- Task 6: done — uncommitted — spec_check → `47 checks, 0 failing` (S-48 failed first). The shutter's timer code was removed (paint, start time, text layout, draw block, the dimen cameraui_shutter_timer_textsize). ShutterButton keeps stopShutterTimer on the four stop states. A still taken during a recording keeps the recording's count.
- Task 7: done — uncommitted — spec_check → `48 checks, 0 failing` (S-49 failed first). Checked: a picker tap stores valuesWithBack[position], never the shown text, so the ✓ cannot reach a setting.
- Task 8: done — uncommitted — spec_check → `49 checks, 0 failing` (S-50 failed first, naming the five keys). L4's figures are now dated "as of 4.3.90".
- Task 9: done — uncommitted — spec_check → `50 checks, 0 failing` (S-51 failed first, naming the four spinners).
- Task 10 (part): MIGRATION_NOTES 4.3.103 section and the SPEC §10 row written; spec_check → `50 checks, 0 failing`.
- Whole-branch review (fresh opus reviewer): 1 High, 2 Medium, 6 Low. Fixed, each check failing first:
  - High: the self-timer states never reached the pill. They now go through the new CameraApiManager.fireCaptureState (S-48 requires it; new mutant).
  - Medium: the preview transform is re-applied when the view's size changes, via a layout listener (S-44 extended; new mutant). The one-off post is gone.
  - Medium: an Enabled event no longer re-shows the scale with no button (S-45 extended; new mutant).
  - Low (gate): S-45 counts call sites only and checks the Hidden path's method reference.
  - Low (gate): S-48 has a second mutant for the shutter's drawText.
- Low, left open:
  - onDestroyView does not go through detachCurrentButton;
  - the picker defaults `selected = 2` when the stored value is not offered, so the first value gets the ✓ (predates this batch);
  - InfoOverlayModelView.start() does not reset the count;
  - TalkBack reads "✓" as well as "selected";
  - plan deviation: the S-48 mutant deletes `case image_capture_start:`, not the shutter's drawText; a second mutant now covers drawText.
- First mutant run stopped (tree changed under it); its temp copy was removed.
- Mutant proof on the post-review tree: `57 mutants, 0 surviving`.
- Low findings fixed too (owner asked), each extended check failing first, each with a new mutant:
  - onDestroyView detaches the strip button (S-45);
  - InfoOverlayModelView.start() starts the count from nothing (S-48);
  - the picker's rows carry the value's name as their content description (S-49);
  - an unmatched stored value marks no row, and the list opens at its title (S-49; `selected = 2` predated this batch).
  - SPEC C19, C6 and D8 amended to match. spec_check → `50 checks, 0 failing`.
- Task 10: done — uncommitted.
  - `python tools/spec_check_mutants.py` → `61 mutants, 0 surviving`.
  - `walk.py build` → `build exit=0` (spec_check 50/0, purpose map 0 problems; APK GlassCam_debug_4.3.103.apk is newer than every source edit).
  - `gradlew.bat lintDebug` → `BUILD SUCCESSFUL`. No lint issue in the touched files comes from this batch; the ones listed (ObsoleteSdkInt, LabelFor, unused ripple/holder dimens, MissingTranslation) predate it.
- Task 11: done on the 9 Pro, installed with `adb install -r -g -t` rather than walk.py install, to keep the Italian UI.
  - Viewfinder: the frame is drawn 1440 px wide with the first lit row at 0 (full 4:3, centred 533..1974 px); video 16:9 is full height too (left edge 293 px).
  - Strip scrim measured from pixels: the scene is kept at 0.30 under the strip (alpha 0.70; it was 0.60 / alpha 0.40 on 4.3.101).
  - Stray scale: ISO open, close, then Pic → Picture → seekbar 0. A module switch with the scale open keeps ISO lit with its scale (consistent).
  - Timer: recording shows `● REC 0:03` in the pill and a clean stop square; a 5 s self-timer shows `0:03` in the pill; the self-timer was set back to 0.
  - 200% text: strip values in full ("(A)4876", "(A)1/15", "0,0"), with the same bounds as at 100%.
  - Picker: "✓ Veloce", content description "Veloce", selected="true"; the other rows selected="false".
  - Converter: "Dimensione riga personalizzata" and "Livello del nero:" labelled; the unknown-raw toast now reads "File RAW sconosciuto: …" (it was blank); the four spinners are 48 dp.
  - Clean-up: the walk's JPEG and MP4 deleted through MediaStore (files identical to before); /sdcard/critique removed; font scale 1.0 and physical density 480; launcher in front.
  - Not walked: the notification-shade resize case on its own (shot 04, taken after the bars showed and hid during a recording, measured full height); the 6T and the Nord; a real white scene (the strip's alpha was measured instead).
- Committed ae7bd43 (batch) + e511f21 (README "How changes land"); PR haziaferi/GlassCam#5 opened; CI 7/7 green.
- 6T walk (2026-11-21 evening, Android 11, 450 dpi, English, dark room):
  - Viewfinder 4:3 drawn 489..1930 px, first lit row 0; video 16:9 full height (left edge 249 = a 1920 px frame centred in the 80..2340 window).
  - The strip was hidden by a saved swipe-down (SHOWMANUALSETTINGS), not missing; a swipe up showed it, and a swipe down hid it again at the end.
  - Stray scale: ISO open 1 seekbar, closed 0, after Pic → Picture 0.
  - 200 % text: the pill's text doubles (35 → 69 px), the strip keeps its boxes and shows "(A)1600", "(A)1/33" in full.
  - Self-timer 5 s: the pill shows 0:04 and the shutter stays clean; back to the clock after the photo; self-timer set back to 0.
  - Notification shade: the window went 2260 → 2125 → 2260 px (two onPreviewSizeChanged lines); after closing, the preview measured 489..1930 px again, full height.
  - **Defect found:** while recording, the screen froze at `● REC 0:03`; the main thread stalled 3.5, 19.6 and 22.8 s, and a stop tap was handled 34 s late. Cause: ShutterAnimationHandler.run measured each pause from the loop's start, so it never slept after the first frame; the timer formatting removed in S-48 had been slowing the loop. Fixed SPEC first: C6 gains `[S-52]`, check_S52 failed first ("the animation loop does not restart its frame clock on every frame"), the fix moves `calcstartTime = System.nanoTime()` into the loop, new mutant. spec_check → `51 checks, 0 failing`; walk.py build → exit 0.
  - With the fix: 6T pill 0:03 → 0:07 live, stop answered at once, no skipped frames; 9 Pro (installed with plain adb install to keep Italian) 0:03 → 0:08 live, stop clean, no skipped frames.
  - Not on the 6T: the picker and the converter (screen-level, walked on the 9 Pro); the strip's darkening (the scene was too dark to measure).
  - Clean-up: 6T: three MP4s and one JPEG deleted through MediaStore, folders identical to before, font scale 1.0, density 450, timeout 600000 as found (the 9 Nov walk had left it there; its saved original is 1800000), launcher in front, now on fixed 4.3.103 (was 4.3.102). 9 Pro: one MP4 deleted, folder identical, back on Picture, launcher in front.
