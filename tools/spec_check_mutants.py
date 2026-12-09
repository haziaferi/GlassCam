"""spec_check_mutants.py -- prove each spec_check check can fail.

    python tools/spec_check_mutants.py        -> one line per mutant, exit 1 if any survives

Copies the tree spec_check reads into a scratch folder, plants one defect per mutant, runs the
copy's spec_check.py and requires a FAIL line for the named tag (not just a non-zero exit: a crash
or an unrelated failure would pass as a kill otherwise). An unplanted control copy must pass.
Several mutants reproduce holes the checks had before the fresh-eyes audit (2026-09-28): S-11
read the root view, S-14 compared find() = -1, S-19 matched "orientation" in screenOrientation,
S-21 tested one layout, removal checks read a duplicated file as absent.
Stdlib only.
"""
import os
import re
import shutil
import subprocess
import sys
import tempfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
PARTS = ["SPEC.md", "build.gradle", "settings.gradle", "gradle/libs.versions.toml", "app/build.gradle",
         "tools/spec_check.py", "app/src/main/AndroidManifest.xml", "app/src/main/java", "app/src/main/res",
         "app/src/main/jni/freedcam", "app/src/main/jni/LibRaw", "app/src/main/jni/tiff",
         "app/src/main/jni/VENDORED.json", "tools/vendor_libs.py"]
J = "app/src/main/java/glasscam"
L = "app/src/main/res/layout"

# (tag that must FAIL, description, [(path, old, new) | ("copy", src, dst)])
MUTANTS = [
    ("S-01", "allowBackup turned on, with the old string left in a comment",
     [("app/src/main/AndroidManifest.xml", 'android:allowBackup="false"', 'android:allowBackup="true"'),
      ("app/src/main/AndroidManifest.xml", "    <application", '    <!-- android:allowBackup="false" -->\n    <application')]),
    ("S-05", "a revoked grant rethrown instead of reading as no folder",
     [(f"{J}/file/FileListController.java",
       "        } catch (SecurityException ex) {\n            Log.WriteEx(ex);\n            return null;\n        }",
       "        } catch (SecurityException ex) {\n            Log.WriteEx(ex);\n            throw ex;\n        }")]),
    ("S-06", "a second raiser of onCaptureSaved",
     [(f"{J}/file/FileListController.java", "            files.add(file);\n            SortFileHolder(files);",
       "            files.add(file);\n            fireCaptureSaved(file);\n            SortFileHolder(files);")]),
    ("S-08", "the cell no longer asks for the newest photo",
     [(f"{J}/cam/ui/themenextgen/view/NextGenGalleryButton.java",
       "            intent.putExtra(ActivityGlassCamViewer.EXTRA_OPEN_NEWEST_PHOTO, true);\n", "")]),
    ("S-08", "the viewer lands on the grid again instead of the newest photo",
     [(f"{J}/viewer/ActivityGlassCamViewer.java",
       "                    gridViewFragmentModelView.openNewestFolder();\n                    showNewestPhoto();\n",
       "                    gridViewFragmentModelView.openNewestFolder();\n")]),
    ("S-08", "a duplicate NextGenGalleryButton.java (jfile used to read it as absent)",
     [("copy", f"{J}/cam/ui/themenextgen/view/NextGenGalleryButton.java", f"{J}/viewer/NextGenGalleryButton.java")]),
    ("S-11", "setting_holder shrinks to wrap_content while the root stays match_parent",
     [(f"{L}/nextgen_setting_fragment.xml", None, None)]),   # handled in plant_s11
    ("S-14", "the chips row loses its id (find() = -1 used to pass)",
     [(f"{L}/nextgen_setting_fragment.xml", '@+id/settings_chips_scroll"', '@+id/settings_chips_scrollx"')]),
    ("S-17", "a GitHub URL in a string resource",
     [("app/src/main/res/values/strings.xml", "</resources>",
       '    <string name="x_update">https://github.com/KillerInk/FreeDcam/releases</string>\n</resources>')]),
    ("S-19", "the share activity drops orientation from configChanges (screenOrientation still matches)",
     [("app/src/main/AndroidManifest.xml", None, None)]),   # handled in plant_s19
    ("S-21", "an orphan layout",
     [("copy", f"{L}/nextgen_setting_section.xml", f"{L}/zz_orphan_layout.xml")]),
    ("S-22", "a viewer button back to 40 dp wide",
     [(f"{L}/glasscamviewer_screenslide_fragment.xml",
       '                android:layout_width="@dimen/glasscamviewer_topbar_height"\n                android:layout_height="@dimen/glasscamviewer_topbar_height"\n                android:id="@+id/button_info"',
       '                android:layout_width="40dp"\n                android:layout_height="@dimen/glasscamviewer_topbar_height"\n                android:id="@+id/button_info"')]),
    ("S-23", "a text size in dp",
     [(f"{L}/glasscamviewer_screenslide_fragment.xml",
       'setVisibility="@{screenslideFragmentModel.infoButtonModel.visibility}"\n                android:textSize="10sp"',
       'setVisibility="@{screenslideFragmentModel.infoButtonModel.visibility}"\n                android:textSize="10dp"')]),
    ("S-24", "GlassGallery loses its landscape lock",
     [("app/src/main/AndroidManifest.xml",
       '            android:label="GlassGallery"\n            android:screenOrientation="landscape"',
       '            android:label="GlassGallery"')]),
    ("S-25", "the value scale goes back to the left band",
     [(f"{L}/nextgen_cameraui_manual_fragment_rotatingseekbar.xml",
       '        android:layout_alignParentEnd="true"\n        android:layout_alignParentRight="true"',
       '        android:layout_alignParentStart="true"\n        android:layout_alignParentLeft="true"')]),
    ("S-26", "Play on a DNG again",
     [(f"{J}/viewer/screenslide/modelview/ScreenSlideFragmentModelView.java",
       "playButton.setVisibility(false);   // a DNG is a still too", "playButton.setVisibility(true);   // a DNG is a still too")]),
    ("S-26", "the Play button unbound again (the Batch 2 bug)",
     [(f"{L}/glasscamviewer_screenslide_fragment.xml",
       '                setVisibility="@{screenslideFragmentModel.playButton.visibility}"\n', "")]),
    ("S-27", "a detector passes the translated array again (the 6T's noise reduction Off)",
     [(f"{J}/cam/apis/featuredetector/camera2/DenoisParameterDetector.java",
       "settingsManager.get(SettingKeys.DENOISE), R.array.denoiseModes,settingsManager);",
       "settingsManager.get(SettingKeys.DENOISE), GlassCamApplication.getStringArrayFromRessource(R.array.denoiseModes),settingsManager);")]),
    ("S-28", "a preview write bypasses previewValue",
     [(f"{J}/cam/apis/camera2/CaptureSessionHandler.java",
       "        Log.d(TAG, \"SetParameter :\" + key.getName() + \" to \" + value);\n        mPreviewRequestBuilder.set(key,previewValue(key,value));",
       "        Log.d(TAG, \"SetParameter :\" + key.getName() + \" to \" + value);\n        mPreviewRequestBuilder.set(key,value);")]),
    ("S-29", "two histogram buttons again",
     [(f"{J}/cam/ui/themenextgen/fragment/NextGenCameraUiFragment.java",
       "if (parameterHandler.get(SettingKeys.HISTOGRAM) != null && parameterHandler.get(SettingKeys.HISTOGRAM_STATS_QCOM) == null)",
       "if (parameterHandler.get(SettingKeys.HISTOGRAM) != null)")]),
    ("S-30", "the AE mode row offers the flash variants again",
     [(f"{J}/cam/apis/featuredetector/camera2/AutoExposureModeDetector.java",
       "        settingsManager.get(SettingKeys.EXPOSURE_MODE).setValues(keep.toArray(new String[0]));\n", "")]),
    ("S-30", "the on/off filter compares whole 'label,mode' entries again (hid the row on the 6T)",
     [(f"{J}/cam/apis/featuredetector/camera2/AutoExposureModeDetector.java",
       "                if (label.equals(on) || label.equals(off))", "                if (v.equals(on) || v.equals(off))")]),
    ("S-30", "red-eye dropped from the Flash toggle",
     [(f"{J}/cam/apis/camera2/parameters/modes/FlashMode.java",
       "CaptureRequest.CONTROL_AE_MODE,CaptureRequest.CONTROL_AE_MODE_ON_AUTO_FLASH_REDEYE,false",
       "CaptureRequest.CONTROL_AE_MODE,CaptureRequest.CONTROL_AE_MODE_ON_AUTO_FLASH,false")]),
    ("S-31", "the camera key does nothing again",
     [(f"{J}/cam/ui/KeyPressedController.java",
       "            if (keyCode == KeyEvent.KEYCODE_CAMERA || keyCode == KeyEvent.KEYCODE_3D_MODE)\n                startWork(keyCode);\n", "")]),
    ("S-32", "a second MFNR row",
     [(f"{J}/cam/ui/themenextgen/layoutconfig/SettingGroupConfig.java",
       "        group.add(new SettingItemConfig(SettingKeys.MTK_AOV_MODE,",
       "        group.add(new SettingItemConfig(SettingKeys.XIAOMI_MFNR, R.string.setting_mfnr_header,R.string.setting_mfnr_description,false, SettingItemConfig.ViewType.Boolean));\n        group.add(new SettingItemConfig(SettingKeys.MTK_AOV_MODE,")]),
    ("S-33", "the wildcard MIME type that crashed every capture on Android 14",
     [(f"{J}/file/MediaStoreController.java",
       "newImg.put(MediaStore.Images.Media.MIME_TYPE, mime);", 'newImg.put(MediaStore.Images.Media.MIME_TYPE, "image/*");')]),
    ("S-33", "raw dumps back into DCIM",
     [(f"{J}/file/MediaStoreController.java",
       'public static final String DUMPS_PATH = "Documents/GlassCam/";', 'public static final String DUMPS_PATH = "DCIM/GlassCam/";')]),
    ("S-30", "the auto and always flash icons swapped back",
     [("app/src/main/res/values/fontglyphs.xml",
       'name="font_flash_auto" translatable="false">\\uE021<', 'name="font_flash_auto" translatable="false">\\uE018<')]),
    ("S-34", "the malloc'd DNG preview image deleted again",
     [("app/src/main/jni/freedcam/LibRawWrapper.cpp", "    LibRaw::dcraw_clear_mem(image);\n", "    delete image;\n")]),
    ("S-34", "the file buffer leaks: recycle() stops freeing it",
     [("app/src/main/jni/freedcam/LibRawWrapper.cpp", "        free(buffer);\n        buffer = nullptr;\n", "        buffer = nullptr;\n")]),
    ("S-35", "an int loop stepped by the float step again",
     [(f"{J}/cam/apis/basecamera/parameters/AbstractParameter.java", "i <= max; i+=intStep)", "i <= max; i+=step)")]),
    ("S-35", "the ISO list loses its guard against a 0 step from a device XML",
     [(f"{J}/cam/apis/featuredetector/Camera1FeatureDetectorTask.java",
       "        if (step < 1)\n            step = 1; // a device XML without <step> reads 0, and the loop never ended\n        for (int i =miniso;",
       "        for (int i =miniso;")]),
    ("S-35", "the EV list accumulates 0.1 in a float again",
     [(f"{J}/cam/apis/camera2/parameters/ae/GlassCamAeManger.java",
       "        for (int tenths = -50; tenths <= 50; tenths++)\n        {\n            String t = String.format(\"%.1f\", tenths / 10f);\n",
       "        for (float i = -5; i <= 5; i +=0.1)\n        {\n            String t = String.format(\"%.1f\", i);\n")]),
    ("S-36", "a refused .bayer is decoded again on every grid bind",
     [(f"{J}/viewer/helper/BitmapHelper.java",
       "                if (undecodableRaws.contains(file.getName()))\n                    return null;\n", "")]),
    ("S-37", "the DNG stacker sizes its strip with an int product again",
     [("app/src/main/jni/freedcam/DngStacker.cpp",
       "TIFFWriteRawStrip(tif, 0, rawOutputData.data(), (tmsize_t)outSize);",
       "TIFFWriteRawStrip(tif, 0, rawOutputData.data(), ((width*height)*16)/8);")]),
    ("S-38", "a vendored libtiff file edited in place",
     [("app/src/main/jni/tiff/libtiff/tif_dir.c", "#include \"tiffiop.h\"\n", "#include \"tiffiop.h\"\n/* local edit */\n")]),
    ("S-39", "CFAPattern set without its count again",
     [("app/src/main/jni/freedcam/DngWriter.cpp", "TIFFSetField (tif, TIFFTAG_CFAPATTERN, 4, cfa);", "TIFFSetField (tif, TIFFTAG_CFAPATTERN, cfa);")]),
    ("S-39", "GPS latitude passed as the float array again",
     [("app/src/main/jni/freedcam/DngWriter.cpp", "TIFFSetField( tif, GPSTAG_LATITUDE, latitude)", "TIFFSetField( tif, GPSTAG_LATITUDE, gpsInfo->Latitude)")]),
    ("S-40", "the converter without its ScrollView (Convert 0 px tall in landscape)",
     [("app/src/main/res/layout/dngconvertingfragment.xml", "    <ScrollView\n", "    <FrameLayout\n"),
      ("app/src/main/res/layout/dngconvertingfragment.xml", "    </ScrollView>\n", "    </FrameLayout>\n")]),
    ("S-41", "the converter reads a raw dump's URI as a SAF tree again",
     [(f"{J}/viewer/dngconvert/DngConvertingFragment.java",
       "DocumentFile.fromSingleUri(getContext(), Uri.parse(s))", "DocumentFile.fromTreeUri(getContext(), Uri.parse(s))")]),
    ("S-39", "ForwardMatrix1 no longer registered (libtiff 4.7.2 compiles it out: dropped from every DNG)",
     [("app/src/main/jni/freedcam/TiffSetup.h",
       "    {TIFFTAG_FORWARDMATRIX1, -1, -1, TIFF_SRATIONAL, FIELD_CUSTOM, 1, 1, (char *)\"ForwardMatrix1\"},\n", "")]),
    ("S-41", "the converter reopens its output without truncating",
     [(f"{J}/viewer/dngconvert/DngConvertingFragment.java",
       "openFileDescriptor(Uri.parse(target), \"rwt\")", "openFileDescriptor(Uri.parse(target), \"rw\")")]),
    ("S-42", "a restored flash state switches AE back on under a manual exposure",
     [(f"{J}/cam/apis/camera2/parameters/modes/FlashMode.java",
       "        if (isManualExposure()) {", "        if (isManualExposure() && false) {")]),
    ("S-42", "Qualcomm's manual mode leaves a stored auto flash armed",
     [(f"{J}/cam/apis/camera2/parameters/ae/AeManagerCamera2Qcom.java",
       "                cameraWrapperInterface.captureSessionHandler.SetParameterRepeating(CaptureRequest.FLASH_MODE,CaptureRequest.FLASH_MODE_OFF,true);\n", "")]),
    ("S-44", "the preview transform sized from the screen again",
     [(f"{J}/cam/previewpostprocessing/NormalPreview.java",
       "int viewW = view.getWidth() > 0 ? view.getWidth() : displaySize.x;", "int viewW = displaySize.x;")]),
    ("S-44", "a resized preview view keeps the old transform",
     [(f"{J}/cam/previewpostprocessing/NormalPreview.java",
       "                applyTransform(frameW, frameH, frameRotation);", "                ;")]),
    ("S-45", "the dropped strip button keeps its observer",
     [(f"{J}/cam/ui/themenextgen/fragment/NextGenManualsFragment.java",
       "            currentButton.getParameter().removeOnPropertyChangedCallback(selectedParameterObserver);\n            currentButton.SetActive(false);\n            currentButton = null;",
       "            currentButton.SetActive(false);\n            currentButton = null;")]),
    ("S-45", "an Enabled event re-shows the scale with no button active",
     [(f"{J}/cam/ui/themenextgen/fragment/NextGenManualsFragment.java",
       "                    if (currentButton != null)   // queued before a detach: no scale without its button\n",
       "")]),
    ("S-45", "a destroyed strip keeps its button's observer",
     [(f"{J}/cam/ui/themenextgen/fragment/NextGenManualsFragment.java",
       "        detachCurrentButton();\n        super.onDestroyView();", "        super.onDestroyView();")]),
    ("S-48", "a resume keeps the count of a capture whose stop was lost",
     [(f"{J}/cam/ui/infooverlay/modelview/InfoOverlayModelView.java",
       "        countingSince = 0;\n        recording = false;\n        if (cameraApiManager != null)",
       "        if (cameraApiManager != null)")]),
    ("S-49", "TalkBack reads the check mark as part of the value again",
     [(f"{J}/cam/ui/themenextgen/adapter/NextGenSettingValuePickerAdapter.java",
       "        holder.itemView.setContentDescription(label);\n", "")]),
    ("S-49", "an unmatched stored value marks the first value again",
     [(f"{J}/cam/ui/themenextgen/fragment/NextGenSettingDummyFragment.java",
       "        int selected = -1;", "        int selected = 2;")]),
    ("S-46", "the strip value grows with the system text size again",
     [(f"{J}/cam/ui/themenextgen/view/button/NextGenManualButton.java",
       "        binding.textViewValue.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 9f);\n", "")]),
    ("S-47", "the strip back on the 40 % scrim",
     [("app/src/main/res/drawable/halfroundtopcorners.xml",
       '<solid android:color="@color/nextgen_control_scrim"/>', '<solid android:color="#66000000"/>')]),
    ("S-48", "the self-timer start kept inside the shutter again",
     [(f"{J}/views/shutter/ShutterButton.java",
       "cameraApiManager.fireCaptureState(CaptureStates.selftimerstart);", "setCaptureState(CaptureStates.selftimerstart);")]),
    ("S-48", "the shutter draws a timer again",
     [(f"{J}/views/shutter/ShutterAnimationHandler.java",
       "canvas.drawCircle(halfsize, halfsize, shutter_open_radius, transparent);",
       "canvas.drawCircle(halfsize, halfsize, shutter_open_radius, transparent);\n            canvas.drawText(\"0:01\", halfsize, halfsize, red);")]),
    ("S-48", "the pill stops counting a long exposure",
     [(f"{J}/cam/ui/infooverlay/modelview/InfoOverlayModelView.java",
       "            case image_capture_start:\n", "")]),
    ("S-49", "the picker's selected value back to colour alone for TalkBack",
     [(f"{J}/cam/ui/themenextgen/adapter/NextGenSettingValuePickerAdapter.java",
       "        holder.itemView.setSelected(position == selected);\n", "")]),
    ("S-50", "the Italian black-level label emptied again",
     [("app/src/main/res/values-it/strings.xml",
       '<string name="blacklevel">Livello del nero:</string>', '<string name="blacklevel"></string>')]),
    ("S-51", "the Output DNG picker back to wrap_content height",
     [(f"{L}/dngconvertingfragment.xml",
       '            android:id="@+id/spinner_rawFormat"\n            android:minHeight="48dp"\n',
       '            android:id="@+id/spinner_rawFormat"\n')]),
    ("S-52", "the shutter's frame clock started once, before the loop",
     [(f"{J}/views/shutter/ShutterAnimationHandler.java",
       "            calcstartTime = System.nanoTime();\n            draw();", "            draw();")]),
    ("S-53", "the Location row answers On whatever the setting says",
     [(f"{J}/cam/apis/basecamera/parameters/modes/GpsParameter.java",
       "settingsManager.getGlobal(SettingKeys.LOCATION_MODE).get() ? R.string.on_ : R.string.off_);",
       "true ? R.string.on_ : R.string.off_);")]),
    ("S-53", "a null fix skips the GPS key again",
     [(f"{J}/cam/apis/camera2/modules/PictureModuleApi2.java",
       "            cameraUiWrapper.captureSessionHandler.SetCaptureParameter(CaptureRequest.JPEG_GPS_LOCATION, currentLocation);",
       "            if (currentLocation != null)\n                cameraUiWrapper.captureSessionHandler.SetCaptureParameter(CaptureRequest.JPEG_GPS_LOCATION, currentLocation);")]),
    ("S-53", "a null fix skips the GPS key again, written with braces",
     [(f"{J}/cam/apis/camera2/modules/PictureModuleApi2.java",
       "            cameraUiWrapper.captureSessionHandler.SetCaptureParameter(CaptureRequest.JPEG_GPS_LOCATION, currentLocation);",
       "            if (currentLocation != null) {\n                cameraUiWrapper.captureSessionHandler.SetCaptureParameter(CaptureRequest.JPEG_GPS_LOCATION, currentLocation);\n            }")]),
    ("S-53", "resuming no longer restarts the location listener",
     [(f"{J}/utils/LocationManager.java",
       "    @OnLifecycleEvent(Lifecycle.Event.ON_RESUME)\n    public void onResume()\n    {\n        startListing();\n    }",
       "    /*@OnLifecycleEvent(Lifecycle.Event.ON_RESUME)\n    public void onResume()\n    {\n        startListing();\n    }*/")]),
    ("S-53", "Location off leaves the listener running",
     [(f"{J}/cam/apis/basecamera/parameters/modes/GpsParameter.java",
       "            locationManager.stopLocationListining();\n", "")]),
    ("S-54", "the share activity takes any EXTRA_OUTPUT again",
     [(f"{J}/cam/ActivityGlassCamShare.java",
       "if (outputUri == null || !isCallerGrantedOutput(callerIntent, outputUri)) {",
       "if (outputUri == null) {")]),
    ("S-54", "the grant check stops looking at ClipData",
     [(f"{J}/cam/ActivityGlassCamShare.java", "ClipData clip = intent.getClipData();", "ClipData clip = null;")]),
    ("S-55", "the secure_camera extra starts the lock-screen camera again",
     [(f"{J}/cam/ui/SecureCamera.java",
       "                || MediaStore.ACTION_IMAGE_CAPTURE_SECURE.equals(action);",
       "                || MediaStore.ACTION_IMAGE_CAPTURE_SECURE.equals(action)\n                || intent.getBooleanExtra(SECURE_CAMERA_EXTRA, false);")]),
    ("S-55", "the locked pager keeps all three pages",
     [(f"{J}/cam/ui/themenextgen/adapter/NextGenCameraUiSlidePagerAdapter.java",
       "return cameraOnly ? 1 : 3;", "return 3;")]),
    ("S-55", "a phone locked again after an unlock keeps the full pager",
     [(f"{J}/cam/ui/themenextgen/NextGenMainFragment.java",
       "        else if (uiViewPagerAdapter != null && !uiViewPagerAdapter.isCameraOnly() && isLockedSecureCamera())\n"
       "            initScreenSlide();", "")]),
    ("S-55", "the pager is built full whatever the lock says",
     [(f"{J}/cam/ui/themenextgen/NextGenMainFragment.java",
       "        boolean cameraOnly = isLockedSecureCamera();", "        boolean cameraOnly = isLockedSecureCamera() && false;")]),
    ("S-55", "isLockedSecureCamera always answers unlocked",
     [(f"{J}/cam/ActivityGlassCamMain.java",
       "        return keyguard != null && keyguard.isKeyguardLocked();", "        return false;")]),
    ("S-55", "runUnlocked runs its action without the unlock",
     [(f"{J}/cam/ActivityGlassCamMain.java",
       "        if (!isLockedSecureCamera()) {\n            then.run();", "        if (true) {\n            then.run();")]),
    ("S-55", "the gallery cell opens the viewer on a locked phone",
     [(f"{J}/cam/ui/themenextgen/view/NextGenGalleryButton.java",
       "camera.runUnlocked(open);", "open.run();")]),
    ("S-56", "processTight reads a short buffer again",
     [("app/src/main/jni/freedcam/DngWriter.cpp",
       '        LOGD("processTight: %ld bytes hold no %d rows of %d", rawSize, dngProfile->rawheight, dngProfile->rowSize);\n        return;',
       '        LOGD("processTight: %ld bytes hold no %d rows of %d", rawSize, dngProfile->rawheight, dngProfile->rowSize);')]),
    ("S-56", "process10tight takes rawSize/height for the stride again (shears padded dumps)",
     [("app/src/main/jni/freedcam/DngWriter.cpp",
       "const long stride = -(-5 * dngProfile->rawwidht >> 5) << 3;", "const long stride = rawSize / height;")]),
    ("S-56", "Camera2 RAW10 copied at the plane's stride again",
     [(f"{J}/cam/apis/camera2/modules/capture/RawImageCapture.java",
       "int stride = ((5 * width + 31) >> 5) << 3;", "int stride = plane.getRowStride();")]),
    ("S-56", "the quad-bayer path leaves the 16-bit size check",
     [("app/src/main/jni/freedcam/DngWriter.cpp",
       "            || dngProfile->rawType == RAW_16BIT\n            || dngProfile->rawType == QUADBAYER_16BIT;",
       "            || dngProfile->rawType == RAW_16BIT;")]),
    ("S-56", "processTight measures one row against the buffer",
     [("app/src/main/jni/freedcam/DngWriter.cpp",
       '    const size_t needed = (size_t)dngProfile->rowSize * dngProfile->rawheight;\n    if (rawSize <= 0 || needed > (size_t)rawSize) {\n        rawRefused = true;\n        LOGD("processTight',
       '    const size_t needed = (size_t)dngProfile->rowSize;\n    if (rawSize <= 0 || needed > (size_t)rawSize) {\n        rawRefused = true;\n        LOGD("processTight')]),
    ("S-56", "copyString drops its terminator byte",
     [("app/src/main/jni/freedcam/JniUtils.h", "char* out = new char[len + 1];", "char* out = new char[len];")]),
    ("S-56", "the stacker reads strip 0 only",
     [("app/src/main/jni/freedcam/DngStacker.cpp", "tstrip_t strips = TIFFNumberOfStrips(tif);", "tstrip_t strips = 1;")]),
    ("S-56", "the direct-buffer path leaves rawSize unset",
     [("app/src/main/jni/freedcam/RawToDng.cpp",
       "writer->rawSize = (writer->bayerBytes != NULL && capacity > 0) ? (long)capacity : 0;", "")]),
    ("S-57", "a result is paired with whatever image came",
     [(f"{J}/cam/apis/camera2/modules/capture/RawImageCapture.java",
       "    protected boolean pairsResultByTimestamp() {\n        return true;",
       "    protected boolean pairsResultByTimestamp() {\n        return false;")]),
    ("S-57", "a mismatched pair drops the newer half",
     [(f"{J}/cam/apis/camera2/modules/capture/AbstractImageCapture.java",
       "if (image.getTimestamp() < resultTs) {", "if (image.getTimestamp() > resultTs) {")]),
    ("S-57", "resetTask keeps the frame's result",
     [(f"{J}/cam/apis/camera2/modules/capture/AbstractImageCapture.java",
       "            task = null;\n            result = null;", "            task = null;")]),
    ("S-57", "an unpaired image is replaced without a close",
     [(f"{J}/cam/apis/camera2/modules/capture/AbstractImageCapture.java",
       "            if (image != null)\n                image.close();\n            image = next;", "            image = next;")]),
    ("S-57", "getSaveTask waits without a deadline",
     [(f"{J}/cam/apis/camera2/modules/capture/AbstractImageCapture.java",
       "                    this.wait(left);", "                    this.wait();")]),
    ("S-57", "RAW10 hands its Image to the save task again",
     [(f"{J}/cam/apis/camera2/modules/capture/RawImageCapture.java",
       "process_rawWithDngConverter(bytes, DngProfile.Mipi,", "process_rawWithDngConverter(image, DngProfile.Mipi,")]),
    ("S-58", "Af-Bracket takes the setting's index again",
     [(f"{J}/cam/apis/camera2/modules/AfBracketApi2.java",
       "PICSTOTAKE = BurstCounter.getBurstCount();", "PICSTOTAKE = BurstCounter.getBurstCount() - 1;")]),
    ("S-58", "the last bracket frame leaves the AF mode it set",
     [(f"{J}/cam/apis/camera2/modules/AfBracketApi2.java",
       "            cameraUiWrapper.captureSessionHandler.SetPreviewParameter(CaptureRequest.CONTROL_AF_MODE, afModeBefore, true);\n", "")]),
    ("S-59", "the interval waits for a save without a deadline",
     [(f"{J}/cam/apis/basecamera/modules/IntervalHandler.java",
       "waitForCaptureEnd.wait(Math.min(left, MODULE_POLL_MS));", "waitForCaptureEnd.wait();")]),
    ("S-59", "a late second save notice starts the next capture while one runs",
     [(f"{J}/cam/apis/basecamera/modules/IntervalHandler.java",
       "while ((!captureDone || module.isWorking()) && working && run == myRun)", "while (!captureDone && working && run == myRun)")]),
    ("S-59", "a notice left from the previous capture ends the next wait",
     [(f"{J}/cam/apis/basecamera/modules/IntervalHandler.java",
       "                    armCapture();\n                    module.SuperDoTheWork();", "                    module.SuperDoTheWork();")]),
    ("S-59", "a cancel before the loop starts leaks its handler",
     [(f"{J}/cam/apis/basecamera/modules/IntervalHandler.java",
       "            if (!working)\n                return;   // cancelled between StartInterval and here", "            if (false)\n                return;   // cancelled between StartInterval and here")]),
    ("S-59", "Destroy can null the module again",
     [(f"{J}/cam/apis/basecamera/modules/IntervalHandler.java",
       "private final SuperDoWork picmodule;", "private SuperDoWork picmodule;")]),
    ("S-59", "a stop leaves the loop asleep",
     [(f"{J}/cam/apis/basecamera/modules/IntervalHandler.java",
       "            waitForCaptureEnd.notifyAll();   // B1: wake a loop waiting on a capture so it ends now\n", "")]),
    ("S-59", "a failed save leaves the interval waiting for the timeout",
     [(f"{J}/cam/apis/camera2/modules/IntervalApi2.java",
       "        intervalHandler.notifyImageCaptured();   // B1/F2: a failed save ends the wait now, not at the timeout\n", "")]),
    ("S-60", "the recording session's close rebuilds the preview after a teardown",
     [(f"{J}/cam/apis/camera2/modules/VideoModuleApi2.java",
       "            if (restartPreviewOnClose.getAndSet(false))   // only after a stop the user asked for (D7)\n                startPreview();",
       "            startPreview();")]),
    ("S-60", "tearing the module down asks for a preview restart",
     [(f"{J}/cam/apis/camera2/modules/VideoModuleApi2.java",
       "            stopRecording(true, false);", "            stopRecording(true);")]),
    ("S-60", "a stop the person asked for no longer brings the preview back",
     [(f"{J}/cam/apis/camera2/modules/VideoModuleApi2.java",
       "        stopRecording(removesurface, true);", "        stopRecording(removesurface, false);")]),
    ("S-60", "closing drops another activity's camera handler",
     [(f"{J}/cam/apis/basecamera/CameraThreadHandler.java",
       "        if (cameraThreadHandler == owner)\n            cameraThreadHandler = null;", "        cameraThreadHandler = null;")]),
    ("S-60", "a resumed activity leaves another's handler in place",
     [(f"{J}/cam/apis/CameraApiManager.java",
       "        CameraThreadHandler.install(cameraThreadHandler);   // B2: this activity's handler is the live one again\n", "")]),
    ("S-60", "a resume during the feature detector calls a null camera",
     [(f"{J}/cam/apis/CameraApiManager.java",
       "        else if (cam != null && !cam.isCameraOpen()) {", "        else if (!camera.isCameraOpen()) {")]),
    ("S-61", "a RAW save task's held Image is not counted",
     [(f"{J}/cam/apis/camera2/modules/capture/RawImageCapture.java", "task = holdingImage(task);", "")]),
    ("S-61", "the free-Image wait ignores held Images",
     [(f"{J}/cam/apis/camera2/modules/capture/AbstractImageCapture.java",
       "while (imagesHeldByTasks >= max_images - 1)", "while (imagesHeldByTasks >= max_images + 1)")]),
    ("S-61", "DngCreator's unchecked exceptions escape the save thread",
     [(f"{J}/image/ImageTaskDngConverter.java", "catch (IOException | RuntimeException ex)", "catch (IOException ex)")]),
    ("S-62", "WriteDNG reports a refused frame as written",
     [("app/src/main/jni/freedcam/DngWriter.cpp", "    return !rawRefused && !writeFailed;", "    return !rawRefused;")]),
    ("S-62", "a failed flush to full storage is reported as written",
     [("app/src/main/jni/freedcam/DngWriter.cpp", "    if (!TIFFFlush(tif))\n        writeFailed = true;", "    TIFFFlush(tif);")]),
    ("S-62", "a failed save is deleted silently",
     [(f"{J}/image/ImageTask.java", "        GlassCamApplication.fileListController().reportFailedSave(fileholder.getName());\n", "")]),
    ("S-62", "a SAF save is deleted through MediaStore with ID 0",
     [(f"{J}/file/holder/UriHolder.java", "if (DocumentsContract.isDocumentUri(context, mediaStoreUri)) {", "if (false) {")]),
    ("S-62", "an unknown raw type is written without a refusal",
     [("app/src/main/jni/freedcam/DngWriter.cpp",
       "        rawRefused = true;\n        LOGD(\"rawType is not implented\");", "        LOGD(\"rawType is not implented\");")]),
    ("S-62", "a JPEG is reported before it is written",
     [(f"{J}/image/ImageSaveTask.java",
       "                outStream.flush();\n            }\n            written = true;",
       "                outStream.flush();\n                written = true;\n            }")]),
    ("S-62", "a failed save is reported as a capture",
     [(f"{J}/image/ImageSaveTask.java",
       "        deleteFailedSave(fileholder);\n        moduleInterface.internalFireOnWorkFailed();",
       "        moduleInterface.internalFireOnWorkDone(fileholder);")]),
    ("S-63", "the converter reads only what the stream says is available",
     [(f"{J}/viewer/dngconvert/DngConvertingFragment.java",
       "data = readAll(in);", "data = new byte[in.available()];\n            in.read(data);")]),
    ("S-63", "a failed conversion deletes a DNG it never opened",
     [(f"{J}/viewer/dngconvert/DngConvertingFragment.java", "if (created || opened) {", "if (true) {")]),
    ("S-63", "a DNG input is converted onto itself",
     [(f"{J}/viewer/dngconvert/DngConvertingFragment.java", "        if (ext.equalsIgnoreCase(FileEnding.DNG))\n            return null;\n", "")]),
    ("S-63", "the converter can open its own source for writing",
     [(f"{J}/viewer/dngconvert/DngConvertingFragment.java",
       "        if (out == baseHolder || (out != null", "        if (false && (out != null")]),
    ("S-64", "the wider accuracy radius wins",
     [(f"{J}/utils/LocationManager.java",
       "return radius1 < radius2 ? location1 : location2;", "return radius1 > radius2 ? location1 : location2;")]),
    ("S-64", "a stale fix is handed to the capture",
     [(f"{J}/utils/LocationManager.java", "return isFresh(location) ? location : null;", "return location;")]),
    ("S-43", "gesture BACK leaves the app mid-recording",
     [(f"{J}/cam/ActivityGlassCamMain.java",
       "                if (refuseBackWhileCapturing())\n                    return;\n", "")]),
    ("S-43", "an interval counts as running only during each frame",
     [(f"{J}/cam/apis/camera2/modules/IntervalApi2.java",
       "return intervalHandler.IsWorking() || super.isCaptureRunning();", "return super.isCaptureRunning();")]),
    ("S-43", "repeated BACK presses queue a toast each",
     [(f"{J}/cam/ActivityGlassCamMain.java",
       "        if (stopRecordingToast != null)\n            stopRecordingToast.cancel();\n", "")]),
    ("S-43", "a bracket series is never marked running",
     [(f"{J}/cam/apis/camera2/modules/PictureModuleApi2.java",
       "        seriesRunning = isBurstCapture;\n", "")]),
    ("S-13", "the same tag on two clauses",
     [("SPEC.md", "| T6 |", "| T6 | `[S-13]` |")]),
]


def plant_s11(path):
    x = open(path, encoding="utf-8").read()
    i = x.index('android:id="@+id/setting_holder"')
    start = x.rindex("<", 0, i)
    end = x.index(">", i)
    tag = x[start:end]
    new = tag.replace('android:layout_width="match_parent"', 'android:layout_width="wrap_content"', 1)
    assert new != tag, "setting_holder has no match_parent width to plant on"
    open(path, "w", encoding="utf-8", newline="").write(x[:start] + new + x[end:])


def plant_s19(path):
    x = open(path, encoding="utf-8").read()
    i = x.index('android:name="glasscam.cam.ActivityGlassCamShare"')
    j = x.index("</activity>", i)
    block = x[i:j]
    new = re.sub(r'(android:configChanges="[^"]*?)\borientation\|', r"\1", block, count=1)
    assert new != block, "share activity has no orientation| to remove"
    open(path, "w", encoding="utf-8", newline="").write(x[:i] + new + x[j:])


def copy_tree(dst):
    for p in PARTS:
        s, d = os.path.join(ROOT, p), os.path.join(dst, p)
        if os.path.isdir(s):
            shutil.copytree(s, d)
        elif os.path.exists(s):
            os.makedirs(os.path.dirname(d), exist_ok=True)
            shutil.copy2(s, d)


def run(dst):
    out = subprocess.run([sys.executable, os.path.join(dst, "tools", "spec_check.py")], capture_output=True,
                         text=True, encoding="utf-8", env=dict(os.environ, PYTHONUTF8="1"))
    return out.returncode, out.stdout + out.stderr


def main():
    base = tempfile.mkdtemp(prefix="spec_mutants_")
    survivors = 0
    try:
        clean = os.path.join(base, "clean")
        copy_tree(clean)
        code, out = run(clean)
        ok = code == 0 and re.search(r"\b0 failing", out)
        print(("ok  " if ok else "BAD ") + "control: unplanted copy passes")
        if not ok:
            print(out)
            return 1
        for n, (tag, what, plants) in enumerate(MUTANTS):
            d = os.path.join(base, f"m{n}")
            shutil.copytree(clean, d)
            for path, old, new in plants:
                if path == "copy":
                    shutil.copy2(os.path.join(d, old), os.path.join(d, new))
                elif tag == "S-11" and old is None:
                    plant_s11(os.path.join(d, path))
                elif tag == "S-19" and old is None:
                    plant_s19(os.path.join(d, path))
                else:
                    p = os.path.join(d, path)
                    x = open(p, encoding="utf-8").read()
                    assert x.count(old) == 1, f"{tag}: plant anchor found {x.count(old)} times in {path}"
                    open(p, "w", encoding="utf-8", newline="").write(x.replace(old, new))
            code, out = run(d)
            killed = code != 0 and re.search(r"(?m)^FAIL %s\b" % re.escape(tag), out)
            survivors += not killed
            print(("ok  " if killed else "LIVE") + f" {tag}  {what}")
            if not killed:
                print("     " + "\n     ".join(l for l in out.splitlines() if l.startswith("FAIL")) or "     (no FAIL line)")
    finally:
        shutil.rmtree(base, ignore_errors=True)
    print(f"{len(MUTANTS)} mutants, {survivors} surviving")
    return 1 if survivors else 0


if __name__ == "__main__":
    sys.exit(main())
