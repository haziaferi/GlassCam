/*
 *
 *     Copyright (C) 2015 Ingo Fuchs
 *     This program is free software; you can redistribute it and/or modify
 *     it under the terms of the GNU General Public License as published by
 *     the Free Software Foundation; either version 2 of the License, or
 *     (at your option) any later version.
 *
 *     This program is distributed in the hope that it will be useful,
 *     but WITHOUT ANY WARRANTY; without even the implied warranty of
 *     MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *     GNU General Public License for more details.
 *
 *     You should have received a copy of the GNU General Public License along
 *     with this program; if not, write to the Free Software Foundation, Inc.,
 *     51 Franklin Street, Fifth Floor, Boston, MA 02110-1301 USA.
 * /
 */

package glasscam.cam.apis.camera2.modules;

import android.annotation.TargetApi;
import android.graphics.ImageFormat;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CaptureRequest;
import android.location.Location;
import android.os.Build.VERSION_CODES;
import android.os.Handler;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.Size;
import android.view.Surface;

import com.hazia.glasscam.R;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import glasscam.GlassCamApplication;
import glasscam.cam.apis.basecamera.parameters.modes.ToneMapChooser;
import glasscam.cam.apis.camera2.Camera2;
import glasscam.cam.apis.camera2.CameraHolderApi2;
import glasscam.cam.apis.camera2.CameraValuesChangedCaptureCallback;
import glasscam.cam.apis.camera2.modules.capture.AbstractImageCapture;
import glasscam.cam.apis.camera2.modules.capture.ByteImageCapture;
import glasscam.cam.apis.camera2.modules.capture.CaptureController;
import glasscam.cam.apis.camera2.modules.capture.ContinouseYuvCapture;
import glasscam.cam.apis.camera2.modules.capture.JpegCapture;
import glasscam.cam.apis.camera2.modules.capture.RawImageCapture;
import glasscam.cam.apis.camera2.modules.capture.StillImageCapture;
import glasscam.cam.apis.camera2.modules.helper.CaptureType;
import glasscam.cam.apis.camera2.modules.helper.FindOutputHelper;
import glasscam.cam.apis.camera2.modules.helper.Output;
import glasscam.cam.apis.camera2.modules.helper.RdyToSaveImg;
import glasscam.cam.event.capture.CaptureStates;
import glasscam.cam.previewpostprocessing.PreviewController;
import glasscam.file.holder.BaseHolder;
import glasscam.settings.Frameworks;
import glasscam.settings.SettingKeys;
import glasscam.settings.SettingsManager;
import glasscam.utils.Log;
import glasscam.utils.OrientationUtil;


/**
 * Created by troop on 12.12.2014.
 */
@TargetApi(VERSION_CODES.LOLLIPOP)
public class PictureModuleApi2 extends AbstractModuleApi2 implements RdyToSaveImg
{
    private final String TAG = PictureModuleApi2.class.getSimpleName();
    private String picFormat;
    protected Output output;
    private final int STATE_WAIT_FOR_PRECAPTURE = 0;
    private final int STATE_WAIT_FOR_NONPRECAPTURE = 1;
    private final int STATE_PICTURE_TAKEN = 2;
    private int mState = STATE_PICTURE_TAKEN;
    private long mCaptureTimer;
    private static final long PRECAPTURE_TIMEOUT_MS = 1000;
    protected List<BaseHolder> filesSaved;

    private boolean isBurstCapture = false;
    // a burst or bracket series from takePicture() until its capture cycle is done; isWorking
    // drops between frames, so it can't say whether the series is still running
    private volatile boolean seriesRunning = false;
    // C24: a shutter press during a series: it ends after the frame in flight
    private volatile boolean stopSeriesRequested = false;

    private final int max_images = 5;
    private static final long FREE_IMAGE_WAIT_MS = 10000;

    protected CaptureType captureType;
    protected CaptureController captureController;

    protected static class BurstCounter
    {
        private static int burstCount = 1;
        private static int imageCaptured = 0;

        public static synchronized void setBurstCount(int burstCount1)
        {
            burstCount = burstCount1;
        }

        public static synchronized int getBurstCount()
        {
            return burstCount;
        }

        public static synchronized void increase()
        {
            imageCaptured++;
        }

        public static synchronized void resetImagesCaptured()
        {
            imageCaptured = 0;
        }

        public static synchronized int getImageCaptured()
        {
            return imageCaptured;
        }

    }

    public PictureModuleApi2(Camera2 cameraUiWrapper, Handler mBackgroundHandler, Handler mainHandler) {
        super(cameraUiWrapper,mBackgroundHandler,mainHandler);
        name = GlassCamApplication.getStringFromRessources(R.string.module_picture);
        filesSaved = new ArrayList<>();

    }

    @Override
    public String LongName() {
        return "Picture";
    }

    @Override
    public String ShortName() {
        return "Pic";
    }

    public CaptureController getCaptureController()
    {
        return new CaptureController(this);
    }

    @Override
    public void InitModule()
    {
        super.InitModule();
        Log.d(TAG, "InitModule");
        seriesRunning = false;
        stopSeriesRequested = false;
        changeCaptureState(CaptureStates.image_capture_stop);
        captureController = getCaptureController();
        cameraUiWrapper.getParameterHandler().get(SettingKeys.M_BURST).setIntValue(0, true);
        startPreview();
    }

    @Override
    public void DestroyModule()
    {
        captureController.clear();
        Log.d(TAG, "DestroyModule");
        cameraUiWrapper.captureSessionHandler.CloseCaptureSession();
    }

    @Override
    public void DoWork()
    {
        Log.d(TAG, "startWork: start new progress");
        if (seriesRunning) {
            // C24: isWorking drops between frames, so this used to start a second series
            Log.d(TAG, "stop the series after the frame in flight");
            stopSeriesRequested = true;
        }
        else if(!isWorking)
            mBackgroundHandler.post(this::takePicture);
        else if (isWorking)
        {
            mBackgroundHandler.post(()->{
                Log.d(TAG, "cancel capture");
                cameraUiWrapper.captureSessionHandler.cancelCapture();
                finishCapture();
                changeCaptureState(CaptureStates.image_capture_stop);
            });

        }
    }

    @Override
    public void startPreview() {


        Log.d(TAG, "Start Preview");
        setOutputSizesAndCreateImageReader();

        int sensorOrientation = cameraHolder.characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION);
        Log.d(TAG, "sensorOrientation:" + sensorOrientation);
        int orientationToSet = (360 + sensorOrientation)%360;
        Log.d(TAG, "orientation to set :" +orientationToSet);

        // Here, we create a CameraCaptureSession for camera preview

        Size previewSize = cameraUiWrapper.getSizeForPreviewDependingOnImageSize(ImageFormat.YUV_420_888, output.jpeg_width, output.jpeg_height);

        preparePreviewTextureView(orientationToSet, previewSize,previewController,settingsManager,TAG,mainHandler,cameraUiWrapper);

        for (AbstractImageCapture s : captureController.getImageCaptures())
            cameraUiWrapper.captureSessionHandler.AddSurface(s.getSurface(),false);

        cameraUiWrapper.captureSessionHandler.CreateCaptureSession();

        cameraUiWrapper.captureSessionHandler.createImageCaptureRequestBuilder();
        for (AbstractImageCapture s : captureController.getImageCaptures())
            cameraUiWrapper.captureSessionHandler.setImageCaptureSurface(s.getSurface());
        if (parameterHandler.get(SettingKeys.M_BURST) != null)
            parameterHandler.get(SettingKeys.M_BURST).fireStringValueChanged(parameterHandler.get(SettingKeys.M_BURST).getStringValue());
    }

    public static void preparePreviewTextureView(int orientationToSet, Size previewSize, PreviewController previewController,
                                                 SettingsManager settingsManager, String TAG,
                                                 Handler mainHandler, Camera2 cameraWrapperInterface) {
        SurfaceTexture texture = previewController.getSurfaceTexture();
        texture.setDefaultBufferSize(previewSize.getWidth(), previewSize.getHeight());
        Surface previewsurface = new Surface(texture);
        int w = previewSize.getWidth();
        int h = previewSize.getHeight();
        Log.d(TAG, "Preview size to set : " + w + "x" +h);

        Log.d(TAG, "Normal Preview");
        int rotation = 0;
        switch (orientationToSet)
        {
            case 90:
                rotation = 270;
                break;
            case 180:
                rotation =0;
                break;
            case 270: rotation = 270;
                break;
            case 0: rotation = 180;
                break;
        }

        final int or = OrientationUtil.getOrientation(rotation);
        Log.d(TAG, "rotation to set : " + or);
        if (!settingsManager.get(SettingKeys.SWITCH_ASPECT_RATIO).get()) {
            if (or == 0 || or == 180) {
                w = previewSize.getHeight();
                h = previewSize.getWidth();
            }
        }
        else
        {
            if (or == 90 || or == 270) {
                w = previewSize.getHeight();
                h = previewSize.getWidth();
            }
        }
        int finalW1 = w;
        int finalH1 = h;
        previewController.setSize(finalW1, finalH1);
        mainHandler.post(() -> previewController.setRotation(finalW1, finalH1, or));
        cameraWrapperInterface.captureSessionHandler.AddSurface(previewsurface, true);
    }

    private void setOutputSizesAndCreateImageReader() {

        picFormat = settingsManager.get(SettingKeys.PICTURE_FORMAT).get();
        if (TextUtils.isEmpty(picFormat)) {
            picFormat = GlassCamApplication.getStringFromRessources(R.string.pictureformat_jpeg);
            settingsManager.get(SettingKeys.PICTURE_FORMAT).set(picFormat);
            parameterHandler.get(SettingKeys.PICTURE_FORMAT).fireStringValueChanged(picFormat);
        }
        FindOutputHelper findOutputHelper = new FindOutputHelper();
        if (settingsManager.getFrameWork() == Frameworks.HuaweiCamera2Ex)
        {
            output = findOutputHelper.getHuaweiOutput(cameraHolder,settingsManager);
        }
        else {
            output = findOutputHelper.getStockOutput(cameraHolder,settingsManager);
        }


        Log.d(TAG, "ImageReader JPEG");
        captureType = getCaptureType(picFormat,TAG);
        createImageCaptureListners();
    }

    protected void createImageCaptureListners() {
        ByteImageCapture byteImageCapture;
        if (captureType == CaptureType.Jpeg || captureType == CaptureType.JpegDng16 || captureType == CaptureType.JpegDng10)
            byteImageCapture = new JpegCapture(new Size(output.jpeg_width,output.jpeg_height),false,this,".jpg",max_images);
        else
        {
            Size smallestImageSize = Collections.min(
                    Arrays.asList(cameraHolder.map.getOutputSizes(ImageFormat.JPEG)),
                    new CameraHolderApi2.CompareSizesByArea());
            byteImageCapture = new JpegCapture(smallestImageSize,false,this,".jpg",max_images);
        }
        captureController.add(byteImageCapture);
        if (captureType == CaptureType.Yuv) {
            String yuvsize = settingsManager.get(SettingKeys.YUV_SIZE).get();
            String[] split = yuvsize.split("x");
            Size s = new Size(Integer.parseInt(split[0]), Integer.parseInt(split[1]));
            ByteImageCapture yuvimgcapture = new ByteImageCapture(s, ImageFormat.YUV_420_888,false,this,".yuv",max_images);
            captureController.add(yuvimgcapture);
        }

        if (output.raw_format != 0 && isDngCapture())
        {
            RawImageCapture rawImageCapture = new RawImageCapture(new Size(output.raw_width,output.raw_height),output.raw_format,false,this,".dng",max_images);
            captureController.add(rawImageCapture);
            //rawReader = ImageReader.newInstance(output.raw_width, output.raw_height, output.raw_format, MAX_IMAGES);
        }
        else if (output.raw_format != 0 &&  isBayerCapture())
        {
            ByteImageCapture byteImageCapture1 = new ByteImageCapture(new Size(output.raw_width,output.raw_height),output.raw_format,false,this,".bayer",max_images);
            captureController.add(byteImageCapture1);
        }
    }

    private boolean isDngCapture()
    {
        return captureType == CaptureType.JpegDng10  || captureType == CaptureType.JpegDng16 || captureType == CaptureType.Dng16 || captureType == CaptureType.Dng10;
    }

    private boolean isBayerCapture()
    {
        return captureType == CaptureType.Bayer10 || captureType == CaptureType.Bayer16;
    }

    public static CaptureType getCaptureType(String picFormat,String TAG) {
        if (picFormat.equals(GlassCamApplication.getStringFromRessources(R.string.pictureformat_jpeg))) {
            return CaptureType.Jpeg;
        }
        if (picFormat.equals(GlassCamApplication.getStringFromRessources(R.string.pictureformat_yuv))) {
            return CaptureType.Yuv;
        }

        if (picFormat.equals(GlassCamApplication.getStringFromRessources(R.string.pictureformat_dng16)) || picFormat.equals(GlassCamApplication.getStringFromRessources(R.string.pictureformat_jpg_p_dng))) {
            Log.d(TAG, "ImageReader RAW_SENSOR");
            if (picFormat.equals(GlassCamApplication.getStringFromRessources(R.string.pictureformat_dng16))) {
                return CaptureType.Dng16;
            } else {
                return CaptureType.JpegDng16;
            }
        }
        else if (picFormat.equals(GlassCamApplication.getStringFromRessources(R.string.pictureformat_dng10))) {
            Log.d(TAG, "ImageReader RAW10");
            return CaptureType.Dng10;
        }
        else if (picFormat.equals(GlassCamApplication.getStringFromRessources(R.string.pictureformat_dng12))) {
            Log.d(TAG, "ImageReader RAW12");
            return CaptureType.Dng12;
        }
        else if (picFormat.equals(GlassCamApplication.getStringFromRessources(R.string.pictureformat_bayer))) {
            Log.d(TAG, "ImageReader BAYER16");
            return CaptureType.Bayer16;
        }
        else if (picFormat.equals(GlassCamApplication.getStringFromRessources(R.string.pictureformat_bayer10)))
        {
            Log.d(TAG, "ImageReader BAYER10");
            return CaptureType.Bayer10;
        }
        return CaptureType.Jpeg;
    }


    @Override
    public void stopPreview()
    {
        DestroyModule();
    }

    protected void takePicture()
    {
        isWorking = true;
        Log.d(TAG, settingsManager.get(SettingKeys.PICTURE_FORMAT).get());
        BurstCounter.resetImagesCaptured();
        BurstCounter.setBurstCount(Integer.parseInt(parameterHandler.get(SettingKeys.M_BURST).getStringValue()));
        isBurstCapture = BurstCounter.getBurstCount() > 1;
        // C24: the stop request is cleared first, so a press right after the series is marked counts
        stopSeriesRequested = false;
        seriesRunning = isBurstCapture;
        // C24: a series whose last frame failed never handed its files on; don't mix them into this one
        synchronized (this) {
            filesSaved.clear();
        }
        onStartTakePicture();

        Integer aeMode = cameraUiWrapper.captureSessionHandler.getPreviewParameter(CaptureRequest.CONTROL_AE_MODE);
        boolean aeOn = aeMode == null || aeMode != CaptureRequest.CONTROL_AE_MODE_OFF;
        // C25: a precapture with AE off waits only for the AF it starts (startPreCapture); until
        // 4.3.108 it waited for an AE convergence that cannot come, 1 s on every photo (audit D9)
        Integer afMode = cameraUiWrapper.captureSessionHandler.getPreviewParameter(CaptureRequest.CONTROL_AF_MODE);
        if ((settingsManager.hasCamera2Features() && aeOn)
                || afMode == null || afMode != CaptureRequest.CONTROL_AF_MODE_OFF) {
            startPreCapture(aeOn);
        }
        else
        {
            Log.d(TAG, "captureStillPicture");
            captureStillPicture();
        }
    }

    // an unset mode (null) is not continuous; until 4.3.108 it was unboxed and threw
    private boolean isContAutoFocus()
    {
        Integer af = cameraUiWrapper.captureSessionHandler.getPreviewParameter(CaptureRequest.CONTROL_AF_MODE);
        return af != null && (af == CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE || af == CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO);
    }

    private void startPreCapture(boolean aeOn) {
        final boolean waitForAf = isContAutoFocus();
        PictureModuleApi2.this.setCaptureState(STATE_WAIT_FOR_PRECAPTURE);
        cameraUiWrapper.cameraBackroundValuesChangedListner.setWaitForAe_af_lock(new CameraValuesChangedCaptureCallback.WaitForAe_Af_Lock() {
            @Override
            public void on_Ae_Af_Lock(CameraValuesChangedCaptureCallback.AeAfLocker aeAfLocker) {
                Log.d(TAG, "ae locked: " + aeAfLocker.getAeLock() +" af locked: " + aeAfLocker.getAfLock());
                if (mState == STATE_WAIT_FOR_PRECAPTURE) {
                    // C25: wait only for what was started (AE precapture with AE on, AF under continuous AF),
                    // and only on results after the frame that carried the trigger
                    if (((!aeOn || (aeAfLocker.getAeTriggerSeen() && aeAfLocker.getAeLock()))
                            && (!waitForAf || (aeAfLocker.getAfTriggerSeen() && aeAfLocker.getAfLock()))) || hitTimeoutLocked()) {
                        cameraUiWrapper.cameraBackroundValuesChangedListner.setWaitForAe_af_lock(null);
                        setCaptureState(STATE_PICTURE_TAKEN);
                        captureStillPicture();
                    }
                }
            }
        });
        Log.d(TAG,"Start AE Precapture");
        startTimerLocked();

        // C25: one frame carries the triggers; the preview request is back to IDLE after it
        cameraUiWrapper.captureSessionHandler.sendTriggers(aeOn, waitForAf);
    }

    protected void onStartTakePicture()
    {

    }

    /**
     * Capture a still picture. This method should be called when we get a response in
     *
     */
    protected void captureStillPicture() {

        Log.d(TAG,"########### captureStillPicture ###########");

        // D8: a frame needs a free buffer in every reader; RAW saves hold theirs until written, so
        // a burst (or quick taps) waits here for one instead of crashing in acquireLatestImage
        if (captureController != null)
            for (StillImageCapture capture : captureController.getImageCaptures())
                if (!capture.awaitFreeImage(FREE_IMAGE_WAIT_MS))
                    Log.d(TAG, "no free image buffer after " + FREE_IMAGE_WAIT_MS + " ms");

        // C21: geotag only while the stored setting is on, and clear the request's GPS key
        // otherwise - it stays in the still-capture builder until the session is rebuilt.
        Location currentLocation = null;
        if (settingsManager.getGlobal(SettingKeys.LOCATION_MODE).get())
        {
            currentLocation = locationManager.getCurrentLocation();
            Log.d(TAG,"currentLocation null:" +(currentLocation == null));
        }
        try {
            // null removes the GPS coordinates, timestamp and method (CameraMetadataNative.setGpsLocation)
            cameraUiWrapper.captureSessionHandler.SetCaptureParameter(CaptureRequest.JPEG_GPS_LOCATION, currentLocation);
        } catch (IllegalArgumentException ex) {
            Log.WriteEx(ex);
        }

        for (int i = 0; i< captureController.getImageCaptures().size();i++)
        {
            AbstractImageCapture currentCaptureHolder = captureController.getImageCaptures().get(i);
            if (currentCaptureHolder instanceof StillImageCapture) {
                StillImageCapture stillImageCapture = (StillImageCapture) currentCaptureHolder;
                stillImageCapture.setFilePath(getFileString(), settingsManager.GetWriteExternal());
                stillImageCapture.setForceRawToDng(settingsManager.get(SettingKeys.FORCE_RAW_TO_DNG).get());
                stillImageCapture.setToneMapProfile(((ToneMapChooser) cameraUiWrapper.getParameterHandler().get(SettingKeys.TONEMAP_SET)).getToneMap());
                stillImageCapture.setSupport12bitRaw(settingsManager.get(SettingKeys.SUPPORT_12_BIT_RAW).get());
                stillImageCapture.setOrientation(orientationManager.getCurrentOrientation());
                stillImageCapture.setCharacteristics(cameraUiWrapper.getCameraHolder().characteristics);
                stillImageCapture.setCaptureType(captureType);
                stillImageCapture.setLocation(currentLocation);
                String cmat = settingsManager.get(SettingKeys.MATRIX_SET).get();
                if (cmat != null && !TextUtils.isEmpty(cmat) && !cmat.equals("off")) {
                    stillImageCapture.setCustomMatrix(settingsManager.getMatrixesMap().get(cmat));
                }
            }
        }


        cameraUiWrapper.captureSessionHandler.SetCaptureParameter(CaptureRequest.JPEG_ORIENTATION, orientationManager.getCurrentOrientation());
        prepareCaptureBuilder(BurstCounter.getImageCaptured());

        Log.d(TAG, "StartStillCapture");
        if (!cameraUiWrapper.captureSessionHandler.StartImageCapture(captureController)) {
            // C24: never sent, so no callback will end it: end the capture (and its series). Posted, not
            // called: this can run inside a bracket's finishCapture, which would then restore twice.
            stopSeriesRequested = true;
            mBackgroundHandler.post(() -> {
                finishCapture();
                internalFireOnWorkFailed();
            });
            return;
        }
        changeCaptureState(CaptureStates.image_capture_start);
    }

    protected void prepareCaptureBuilder(int captureNum)
    {

    }

    private String getCaptureState(int state)
    {
        switch (state)
        {
            case STATE_WAIT_FOR_PRECAPTURE:
                return "STATE_WAIT_FOR_PRECAPTURE";
            case STATE_PICTURE_TAKEN:
                return "STATE_PICTURE_TAKEN";
            case STATE_WAIT_FOR_NONPRECAPTURE:
                return "STATE_WAIT_FOR_NONPRECAPTURE";
            default:
                return "";
        }
    }

    private void setCaptureState(int state)
    {
        mState = state;
        Log.d(TAG, "mState:" + getCaptureState(state));
    }

    private void startTimerLocked() {
        mCaptureTimer = SystemClock.elapsedRealtime();
    }

    private boolean hitTimeoutLocked() {
        return (SystemClock.elapsedRealtime() - mCaptureTimer) > PRECAPTURE_TIMEOUT_MS;
    }

    protected String getFileString()
    {
        if (BurstCounter.getBurstCount() > 1)
            return fileListController.getNewFilePath(settingsManager.GetWriteExternal(), "_" + BurstCounter.getImageCaptured());
        else
            return fileListController.getNewFilePath(settingsManager.GetWriteExternal(),"");
    }

    /**
     * Reset the capturesession to preview
     *
     */
    protected void finishCapture() {
        isWorking = false;
        changeCaptureState(CaptureStates.image_capture_stop);
        try
        {
            BurstCounter.increase();
            // C24: a stop makes the frames taken the whole series, so the brackets' own
            // finishCapture sees it complete and gives back the AE mode and focus
            if (stopSeriesRequested)
                BurstCounter.setBurstCount(BurstCounter.getImageCaptured());
            Log.d(TAG,"finished Capture:" + BurstCounter.getImageCaptured() + "isBurst:" + isBurstCapture);
            if (BurstCounter.getBurstCount()  > BurstCounter.getImageCaptured()) {
                captureStillPicture();
            }
            /*else if (cameraUiWrapper.getParameterHandler().getAeManagerCamera2().getActiveAeState() == AeStates.manual
                    || cameraUiWrapper.getParameterHandler().getAeManagerCamera2().getActiveAeState() == AeStates.shutter_priority) {
                cameraUiWrapper.captureSessionHandler.CancelRepeatingCaptureSession();
                cameraUiWrapper.captureSessionHandler.SetPreviewParameterRepeating(CaptureRequest.SENSOR_EXPOSURE_TIME, AeManagerCamera2.MAX_PREVIEW_EXPOSURETIME,true);
                cameraUiWrapper.captureSessionHandler.SetPreviewParameterRepeating(CaptureRequest.SENSOR_FRAME_DURATION, AeManagerCamera2.MAX_PREVIEW_EXPOSURETIME,true);
                Log.d(TAG, "CancelRepeatingCaptureSessoion set onSessionRdy");

                onSesssionRdy();
            }*/
            else {
                onSesssionRdy();
            }
        }
        catch (NullPointerException ex) {
            Log.WriteEx(ex);
            // C24: no frame is in flight after this, so nothing else would end the series
            seriesRunning = false;
        }
    }

    @Override
    public boolean isCaptureRunning() {
        return seriesRunning;
    }

    private void onSesssionRdy()
    {
        seriesRunning = false;
        stopSeriesRequested = false;
        Log.d(TAG, "onSessionRdy() ######################### Rdy to Start Preview, CAPTURE CYCLE DONE #####################");

        if (isContAutoFocus()) {
            cameraUiWrapper.captureSessionHandler.SetParameter(CaptureRequest.CONTROL_AF_TRIGGER,
                    CaptureRequest.CONTROL_AF_TRIGGER_CANCEL);
        }
        cameraUiWrapper.captureSessionHandler.SetParameter(CaptureRequest.CONTROL_AF_TRIGGER,
                CaptureRequest.CONTROL_AF_TRIGGER_IDLE);
        cameraUiWrapper.captureSessionHandler.StartRepeatingCaptureSession();
    }


    /**
     * F2: a burst frame whose save failed is not reported, but when it was the burst's last save the
     * frames that did save are still handed on (until 4.3.106 a broken file went with them).
     */
    @Override
    public synchronized void internalFireOnWorkFailed()
    {
        Log.d(TAG, "internalFireOnWorkFailed BurstCount:" + BurstCounter.getBurstCount() + " imageCount:" + BurstCounter.getImageCaptured());
        if (isBurstCapture && BurstCounter.getBurstCount() == BurstCounter.getImageCaptured() && !filesSaved.isEmpty()) {
            fireOnWorkFinish(filesSaved.toArray(new BaseHolder[filesSaved.size()]));
            filesSaved.clear();
        }
    }

    // synchronized: the save pool's threads report concurrently and filesSaved is a plain list
    @Override
    public synchronized void internalFireOnWorkDone(BaseHolder file)
    {
        Log.d(TAG, "internalFireOnWorkDone BurstCount:" + BurstCounter.getBurstCount() + " imageCount:" + BurstCounter.getImageCaptured());
        if (isBurstCapture && BurstCounter.getBurstCount() >= BurstCounter.getImageCaptured()) {
            filesSaved.add(file);
            Log.d(TAG, "internalFireOnWorkDone Burst addFile");
        }
        if (isBurstCapture && BurstCounter.getBurstCount() == BurstCounter.getImageCaptured()) {
            Log.d(TAG, "internalFireOnWorkDone Burst done");
            fireOnWorkFinish(filesSaved.toArray(new BaseHolder[filesSaved.size()]));
            filesSaved.clear();
        } else if (!isBurstCapture)
            fireOnWorkFinish(file);
    }

    @Override
    public void fireOnWorkFinish(BaseHolder file) {
            super.fireOnWorkFinish(file);
    }

    @Override
    public void fireOnWorkFinish(BaseHolder[] files) {
        Log.d(TAG,"fireOnWorkFinish[]");
        super.fireOnWorkFinish(files);
    }

    @Override
    public void onRdyToSaveImg() {
        Log.d(TAG,"onRdyToSaveImg");
        if (settingsManager.getGlobal(SettingKeys.PLAY_SHUTTER_SOUND).get())
            soundPlayer.play();
        finishCapture();
    }

    /**
     * C24: a frame the camera failed counts as taken, so the series goes on or ends, and a burst whose
     * other frames have saved is still handed on. A flushed frame is skipped: abortCaptures (the
     * single-photo cancel in DoWork) and a session close end the capture themselves, and a late flush
     * would otherwise land on the next capture.
     */
    @Override
    public void onCaptureFailed(boolean flushed) {
        Log.d(TAG,"onCaptureFailed flushed:" + flushed);
        if (flushed)
            return;
        finishCapture();
        internalFireOnWorkFailed();
    }
}
