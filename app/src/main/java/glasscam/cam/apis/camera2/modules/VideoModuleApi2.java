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
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCaptureSession.StateCallback;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.location.Location;
import android.media.ImageReader;
import android.media.MediaRecorder;
import android.media.MediaRecorder.VideoSource;
import android.os.Build;
import android.os.Build.VERSION_CODES;
import android.os.Handler;
import android.util.Range;
import android.util.Size;
import android.view.Surface;

import androidx.annotation.NonNull;

import com.hazia.glasscam.R;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import camera2_hidden_keys.qcom.CaptureRequestQcom;
import glasscam.ActivityAbstract;
import glasscam.GlassCamApplication;
import glasscam.cam.ActivityGlassCamMain;
import glasscam.cam.apis.basecamera.parameters.AbstractParameter;
import glasscam.cam.apis.basecamera.record.VideoRecorder;
import glasscam.cam.apis.camera2.Camera2;
import glasscam.cam.apis.camera2.CameraHolderApi2;
import glasscam.cam.apis.camera2.modules.opcodeprocessor.OpcodeProcessor;
import glasscam.cam.apis.camera2.modules.opcodeprocessor.OpcodeProcessorFactory;
import glasscam.cam.apis.camera2.parameters.modes.VideoProfilesApi2;
import glasscam.cam.event.capture.CaptureStates;
import glasscam.cam.ui.handler.UserMessageHandler;
import glasscam.cam.ui.videoprofileeditor.enums.OpCodes;
import glasscam.file.holder.BaseHolder;
import glasscam.file.holder.FileHolder;
import glasscam.settings.SettingKeys;
import glasscam.utils.Log;
import glasscam.utils.OrientationUtil;
import glasscam.utils.PermissionManager;
import glasscam.utils.VideoMediaProfile;

/**
 * Created by troop on 26.11.2015.
 */
@TargetApi(VERSION_CODES.LOLLIPOP)
public class VideoModuleApi2 extends AbstractModuleApi2 {
    private final String TAG = VideoModuleApi2.class.getSimpleName();
    private volatile boolean isRecording;
    /** Set by a stop that should bring the preview back once the recording session has closed. */
    private final AtomicBoolean restartPreviewOnClose = new AtomicBoolean();
    private boolean isLowStorage;
    private VideoMediaProfile currentVideoProfile;
    private Surface previewsurface;
    private Surface recorderSurface;
    private BaseHolder recordingFile;
    //protected ContinouseYuvCapture PicReader;
    protected ImageReader PicReader;

    private VideoRecorder videoRecorder;
    //private Surface inputSurface;

    private OpcodeProcessor opcodeProcessor;
    private OpCodes active_op = OpCodes.off;
    private final PermissionManager permissionManager;
    private final UserMessageHandler userMessageHandler;

    public VideoModuleApi2(Camera2 cameraUiWrapper, Handler mBackgroundHandler, Handler mainHandler) {
        super(cameraUiWrapper, mBackgroundHandler, mainHandler);
        permissionManager = ActivityAbstract.permissionManager();
        userMessageHandler = ActivityGlassCamMain.userMessageHandler();
        name = GlassCamApplication.getStringFromRessources(R.string.module_video);
    }

    @Override
    public String ModuleName() {
        return name;
    }

    @Override
    public boolean isCaptureRunning() {
        return isRecording;
    }

    @Override
    public void DoWork() {
        if (permissionManager.isPermissionGranted(PermissionManager.Permissions.RecordAudio))
            startStopRecording();
        else
            permissionManager.requestPermission(PermissionManager.Permissions.RecordAudio);
    }

    private void startStopRecording() {
        mBackgroundHandler.post(() -> {
            if (!isRecording && !isLowStorage) {
                startRecording(true);
            } else if (isRecording) {
                stopRecording(true);
            }
            if (isLowStorage) {
                userMessageHandler.sendMSG("Can't Record due to low storage space. Free some and try again.", false);
            }
        });

    }

    @Override
    public void IsLowStorage(Boolean x) {
        isLowStorage = x;
    }

    @Override
    public void InitModule() {
        Log.d(TAG, "InitModule");
        super.InitModule();
        changeCaptureState(CaptureStates.video_recording_stop);
        VideoProfilesApi2 profilesApi2 = (VideoProfilesApi2) parameterHandler.get(SettingKeys.VIDEO_PROFILES);
        currentVideoProfile = profilesApi2.GetCameraProfile(settingsManager.get(SettingKeys.VIDEO_PROFILES).get());
        if (currentVideoProfile == null) {
            currentVideoProfile = settingsManager.getMediaProfiles().get(0);
        }
        Log.d(TAG, "VideoMediaProfile: " + currentVideoProfile.getXmlString());
        parameterHandler.get(SettingKeys.VIDEO_PROFILES).fireStringValueChanged(currentVideoProfile.ProfileName);

        active_op = OpCodes.get(currentVideoProfile.opcode);
        Log.d(TAG, "Opcode " + active_op.name() + ":" +active_op.GetInt());
        if (Build.VERSION.SDK_INT >= VERSION_CODES.N && active_op != OpCodes.off) {
            opcodeProcessor = OpcodeProcessorFactory.getOpCodeProcessor(active_op, cameraUiWrapper.captureSessionHandler);
        }

        Log.d(TAG, "Create VideoRecorder");
        videoRecorder = new VideoRecorder(cameraUiWrapper, new MediaRecorder());

       /* if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            inputSurface = MediaCodec.createPersistentInputSurface();
            videoRecorder.setInputSurface(inputSurface);
        }*/

        startPreview();
        if (parameterHandler.get(SettingKeys.PICTURE_FORMAT) != null)
            parameterHandler.get(SettingKeys.PICTURE_FORMAT).setViewState(AbstractParameter.ViewState.Hidden);
        if (parameterHandler.get(SettingKeys.M_BURST) != null)
            parameterHandler.get(SettingKeys.M_BURST).setViewState(AbstractParameter.ViewState.Hidden);
    }

    @Override
    public void DestroyModule() {
        if (parameterHandler.get(SettingKeys.PICTURE_FORMAT) != null)
            parameterHandler.get(SettingKeys.PICTURE_FORMAT).setViewState(AbstractParameter.ViewState.Visible);
        if (parameterHandler.get(SettingKeys.M_BURST) != null)
            parameterHandler.get(SettingKeys.M_BURST).setViewState(AbstractParameter.ViewState.Visible);
        // D7: the recording session closes asynchronously; its onClosed must not rebuild a preview on a
        // module that is being torn down (pause, module switch), whose surfaces are released below.
        // The flag is never raised here (set-then-clear left a window for onClosed in between).
        restartPreviewOnClose.set(false);
        if (isRecording)
            stopRecording(true, false);
        Log.d(TAG, "DestroyModule");
        try {
            videoRecorder.release();
        } catch (NullPointerException ex) {
            Log.WriteEx(ex);
        }
        if (PicReader != null)
        {
            Log.d(TAG, "Close Opcode PicReader");
            Log.d(TAG, "remove surface picture");
            cameraUiWrapper.captureSessionHandler.RemoveSurface(PicReader.getSurface());
            PicReader.close();
            PicReader = null;
        }
        cameraUiWrapper.captureSessionHandler.CloseCaptureSession();
        if (videoRecorder != null)
            videoRecorder.release();
        videoRecorder = null;
        previewsurface = null;
    }

    @Override
    public String LongName() {
        return "Video";
    }

    @Override
    public String ShortName() {
        return "Vid";
    }

    private void startRecording(boolean addSurface) {
        changeCaptureState(CaptureStates.video_recording_start);
        Log.d(TAG, "startRecording");
        startPreviewVideo(addSurface);
    }

    private void stopRecording(boolean removesurface) {
        stopRecording(removesurface, true);
    }

    /** @param restartPreview whether the recording session's close brings the preview back (D7) */
    private void stopRecording(boolean removesurface, boolean restartPreview) {
        Log.d(TAG, "stopRecording");
        videoRecorder.stop();

        cameraUiWrapper.captureSessionHandler.StopRepeatingCaptureSession();
        if (opcodeProcessor != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N)
            opcodeProcessor.stopRecording();
        Log.d(TAG,"remove surface record");
        if (removesurface)
            cameraUiWrapper.captureSessionHandler.RemoveSurface(recorderSurface);
        restartPreviewOnClose.set(restartPreview);
        cameraUiWrapper.captureSessionHandler.CloseCaptureSession();

        recorderSurface = null;
        isRecording = false;

        changeCaptureState(CaptureStates.video_recording_stop);

        // report the Uri the recorder wrote to; recordingFile wraps a root path that does not exist
        BaseHolder saved = videoRecorder.getRecordingHolder();
        fireOnWorkFinish(saved != null ? saved : recordingFile);
    }

    @Override
    public void startPreview() {
        Size previewSize;
        if (currentVideoProfile.Mode != VideoMediaProfile.VideoMode.Highspeed) {
            if (currentVideoProfile.videoFrameWidth > 3840) {
                previewSize = new Size(1280, 720);
            } else {

                previewSize = getSizeForPreviewDependingOnImageSize(cameraHolder.map.getOutputSizes(ImageFormat.YUV_420_888), cameraHolder.characteristics, currentVideoProfile.videoFrameWidth, currentVideoProfile.videoFrameHeight);
            }
        } else {
            if (currentVideoProfile.videoFrameWidth > 3840) {
                previewSize = new Size(3840, 2160);
            } else {
                previewSize = new Size(currentVideoProfile.videoFrameWidth, currentVideoProfile.videoFrameHeight);
            }
        }

        int sensorOrientation = cameraHolder.characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION);
        int orientation = 0;
        int orientationToSet = (360 + sensorOrientation) % 360;

        switch (orientationToSet) {
            case 90:
                orientation = 270;
                break;
            case 180:
                orientation = 180;
                break;
            case 270:
                orientation = 270;
                break;
            case 0:
                orientation = 180;
                break;
        }
        int w, h, or;
        w = previewSize.getWidth();
        h = previewSize.getHeight();
        or = OrientationUtil.getOrientation(orientation);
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
        int finalW = w;
        int finalH = h;
        mainHandler.post(() -> previewController.setRotation(finalW, finalH, or));
        previewController.setSize(finalW, finalH);
        SurfaceTexture texture = previewController.getSurfaceTexture();
        texture.setDefaultBufferSize(w, h);
        previewsurface = new Surface(texture);
        Log.d(TAG, "add preview surface normal");
        cameraUiWrapper.captureSessionHandler.AddSurface(previewsurface, true);

        //Log.d(TAG, "Create Opcode PicReader");
        PicReader = ImageReader.newInstance(320, 240, ImageFormat.JPEG, 3);
        Log.d(TAG, "add surface picture");
        cameraUiWrapper.captureSessionHandler.AddSurface(PicReader.getSurface(), false);

        if (active_op != OpCodes.off && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {


            Log.d(TAG, "Create Preview OpCodeSession" + active_op.name() + ":" + active_op.GetInt());
            applyQcomSettingsToSession(active_op);
            opcodeProcessor.createOpCodeSession(previewSessionCallback);
        } else {
            Log.d(TAG, "Create normal Preview Session");
            cameraUiWrapper.captureSessionHandler.CreateCaptureSession(previewSessionCallback);
        }

    }

    public Size getSizeForPreviewDependingOnImageSize(Size[] choices, CameraCharacteristics characteristics, int mImageWidth, int mImageHeight)
    {
        List<Size> sizes = new ArrayList<>();
        double ratio = (double)mImageWidth/mImageHeight;
        for (Size s : choices)
        {
            if (s.getWidth() <= cameraUiWrapper.captureSessionHandler.displaySize.x && s.getHeight() <= cameraUiWrapper.captureSessionHandler.displaySize.y && (double)s.getWidth()/s.getHeight() == ratio)
                sizes.add(s);

        }
        if (sizes.size() > 0) {
            return Collections.max(sizes, new CameraHolderApi2.CompareSizesByArea());
        } else {
            Log.e(TAG, "Couldn't find any suitable previewSize size");
            return choices[0];
        }
    }

    @Override
    public void stopPreview() {
        DestroyModule();
    }



    private void startPreviewVideo(boolean addsurface)
    {
        String file = fileListController.getNewFilePath(settingsManager.GetWriteExternal(), ".mp4");
        recordingFile = new FileHolder(new File(file),settingsManager.GetWriteExternal());
        //TODO handel uri based holder
        videoRecorder.setRecordingFile(((FileHolder)recordingFile).getFile());
        videoRecorder.setErrorListener((mr, what, extra) -> {
            Log.e(TAG, "error MediaRecorder:" + what + "extra:" + extra);
            recorderEndedRecording();
            if (what == MediaRecorder.MEDIA_ERROR_SERVER_DIED)
                Log.e(TAG, "MEDIA_ERROR_SERVER_DIED");
            else if (what == MediaRecorder.MEDIA_RECORDER_ERROR_UNKNOWN)
                Log.e(TAG, "MEDIA_RECORDER_ERROR_UNKNOWN");
            else if (what == 200)
                Log.e(TAG, "MEDIA_RECORDER_ERROR_VIDEO_NO_SYNC_FRAME");
            else if (what == 1000)
                Log.e(TAG, "MEDIA_RECORDER_TRACK_ERROR_LIST_END");
        });

        videoRecorder.setInfoListener((mr, what, extra) -> {
            Log.d(TAG, "onMediaRecorderInfo what:" + what +" extra:" + extra);
            if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_APPROACHING)
            {
                Log.d(TAG, "MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_APPROACHING");
                setNextFile();
            }
            else if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED)
            {
                Log.d(TAG, "MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED");
                recorderEndedRecording();
            }
            else if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED && extra == 0)
            {
                // reached only when setNextFile at MAX_FILESIZE_APPROACHING could not roll over
                Log.d(TAG, "MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED");
                recorderEndedRecording();
            }
            else if (what == MediaRecorder.MEDIA_RECORDER_INFO_NEXT_OUTPUT_FILE_STARTED)
            {
                Log.d(TAG, "MediaRecorder.MEDIA_RECORDER_INFO_NEXT_OUTPUT_FILE_STARTED");
            }
        });

        if (settingsManager.getGlobal(SettingKeys.LOCATION_MODE).get()){
            Location location = locationManager.getCurrentLocation();
            if (location != null)
                videoRecorder.setLocation(location);
        }
        else
            videoRecorder.setLocation(null);

        videoRecorder.setCurrentVideoProfile(currentVideoProfile);
        videoRecorder.setVideoSource(VideoSource.SURFACE);
        videoRecorder.setOrientation(0);

        if(videoRecorder.prepare()) {
            Log.d(TAG,"video recorder prepared");
            /*if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M)
            {
                recorderSurface = inputSurface;
            }
            else {*/
                recorderSurface = videoRecorder.getSurface();
            //}
            Log.d(TAG, "add surface record");
            if (addsurface)
                cameraUiWrapper.captureSessionHandler.AddSurface(recorderSurface, true);
            applyQcomSettingsToSession(active_op);

            if (active_op != OpCodes.off && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N)
            {
                //opcodeProcessor = OpcodeProcessorFactory.getOpCodeProcessor(active_op, cameraUiWrapper.captureSessionHandler);
                opcodeProcessor.createOpCodeSession(recordingSessionCallback);
            }
            else
            {
                if (currentVideoProfile.Mode != VideoMediaProfile.VideoMode.Highspeed)
                    cameraUiWrapper.captureSessionHandler.CreateCaptureSession(recordingSessionCallback);
                else
                    cameraUiWrapper.captureSessionHandler.CreateHighSpeedCaptureSession(recordingSessionCallback);
            }

        }
        else{
            Log.d(TAG, "failed to prepare Video recorder");
            isRecording = false;
            changeCaptureState(CaptureStates.video_recording_stop);
        }
    }

    /**
     * C24: the recorder has stopped by itself (an error, or a limit it could not roll over). Until
     * 4.3.107 the recording stayed marked running: BACK was refused and the next shutter press
     * "stopped" it. (The pre-Android-8 stop-and-restart roll-over that sat here is dead at minSdk 30.)
     */
    private void recorderEndedRecording() {
        mBackgroundHandler.post(() -> {
            if (isRecording)
                stopRecording(true);
            else
                changeCaptureState(CaptureStates.video_recording_stop);
        });
    }

    private void setNextFile()
    {
        if (Build.VERSION.SDK_INT >= VERSION_CODES.O) {
            Log.d(TAG, "setNextFile");
            String file = fileListController.getNewFilePath(settingsManager.GetWriteExternal(), ".mp4");
            try {
                videoRecorder.setNextFile(new File(file));
            } catch (IOException e) {
                e.printStackTrace();
            }
        }
    }

    private final StateCallback previewSessionCallback = new StateCallback() {

        private final String TAG = VideoModuleApi2.this.TAG + ".previewSessionCallback";

        @Override
        public void onConfigured(@NonNull CameraCaptureSession session) {
            Log.d(TAG, "onConfigured");
            cameraUiWrapper.captureSessionHandler.SetCaptureSession(session);

            cameraUiWrapper.getParameterHandler().SetAppSettingsToParameters();
            cameraUiWrapper.getParameterHandler().setManualSettingsToParameters();
            if (opcodeProcessor != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                Log.d(TAG, "opcodeProcessor.prepareRecording");
                opcodeProcessor.prepareRecording();
            }

            Range<Integer> fps = new Range<>(currentVideoProfile.videoFrameRate, currentVideoProfile.videoFrameRate);
            cameraUiWrapper.captureSessionHandler.SetPreviewParameter(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, fps,false);
            cameraUiWrapper.captureSessionHandler.StartRepeatingCaptureSession();

        }

        @Override
        public void onConfigureFailed(@NonNull CameraCaptureSession session) {
            Log.d(TAG, "onConfigureFailed");
        }

        @Override
        public void onActive(@NonNull CameraCaptureSession session) {
            super.onActive(session);
            Log.d(TAG, "onActive");
        }

        @Override
        public void onClosed(@NonNull CameraCaptureSession session) {
            super.onClosed(session);
            Log.d(TAG, "onClosed");
        }

        @Override
        public void onReady(@NonNull CameraCaptureSession session) {
            super.onReady(session);
            Log.d(TAG, "onReady");
        }

        @Override
        public void onSurfacePrepared(@NonNull CameraCaptureSession session, @NonNull Surface surface) {
            super.onSurfacePrepared(session, surface);
            Log.d(TAG, "onSurfacePrepared");
        }
    };

    private final StateCallback recordingSessionCallback = new StateCallback()
    {

        private final String TAG = VideoModuleApi2.this.TAG + ".recordingSessionCallback";

        @Override
        public void onConfigured(CameraCaptureSession cameraCaptureSession)
        {
            Log.d(TAG, "onConfigured");
            cameraUiWrapper.captureSessionHandler.SetCaptureSession(cameraCaptureSession);
            if (opcodeProcessor != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N)
                opcodeProcessor.startRecording();

            Range<Integer> fps = new Range<>(currentVideoProfile.videoFrameRate, currentVideoProfile.videoFrameRate);
            cameraUiWrapper.captureSessionHandler.SetPreviewParameter(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, fps,true);

            if (currentVideoProfile.Mode != VideoMediaProfile.VideoMode.Highspeed) {
                cameraUiWrapper.captureSessionHandler.StartRepeatingCaptureSession();
            }
            else
            {
                int index = getHFRResIndex();
                cameraHolder.setOpModeForHFRVideoStreamToActiveCamera(index);
                cameraUiWrapper.captureSessionHandler.StartHighspeedCaptureSession();
            }

            videoRecorder.start();
            isRecording = true;
           /* mBackgroundHandler.post(new Runnable() {
                @Override
                public void run() {

                }
            });*/
        }

        @Override
        public void onConfigureFailed(CameraCaptureSession cameraCaptureSession)
        {
            Log.d(TAG, "onConfigureFailed");
            userMessageHandler.sendMSG("Failed to Config CaptureSession",false);
            stopRecording(true);
        }

        @Override
        public void onClosed(@NonNull CameraCaptureSession session) {
            super.onClosed(session);
            Log.d(TAG, "onClosed");
            if (restartPreviewOnClose.getAndSet(false))   // only after a stop the user asked for (D7)
                startPreview();
        }

        @Override
        public void onActive(@NonNull CameraCaptureSession session) {
            super.onActive(session);
            Log.d(TAG, "onActive");
        }

        @Override
        public void onReady(@NonNull CameraCaptureSession session) {
            super.onReady(session);
            Log.d(TAG, "onReady");
        }

        @Override
        public void onSurfacePrepared(@NonNull CameraCaptureSession session, @NonNull Surface surface) {
            super.onSurfacePrepared(session, surface);
            Log.d(TAG, "onSurfacePrepared");
        }
    };

    @Override
    public void internalFireOnWorkDone(BaseHolder file) {

    }

    private int getHFRResIndex()
    {
        int index = -1;
        StreamConfigurationMap smap = cameraHolder.characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        Size[] sizes = smap.getHighSpeedVideoSizes();
        for (int i = 0; i < sizes.length; i++)
        {
            if (sizes[i].getWidth() == currentVideoProfile.videoFrameWidth && sizes[i].getHeight() == currentVideoProfile.videoFrameHeight)
                index = i;
        }
        return index;
    }

    private void applyQcomSettingsToSession(OpCodes active_op) {

        setQcomVideoHdr();
        if (opcodeProcessor != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N)
            opcodeProcessor.applyOpCodeToSession();
    }

    private void setQcomVideoHdr()
    {
        if (settingsManager.get(SettingKeys.QCOM_VIDEO_HDR10).isSupported())
        {
            switch (currentVideoProfile.videoHdr)
            {
                case 0:
                    cameraUiWrapper.captureSessionHandler.SetPreviewParameter(CaptureRequestQcom.HDR10_VIDEO, CaptureRequestQcom.HDR10_VIDEO_OFF, false);
                    break;
                case 1:
                    cameraUiWrapper.captureSessionHandler.SetPreviewParameter(CaptureRequestQcom.HDR10_VIDEO, CaptureRequestQcom.HDR10_VIDEO_HLG, false);
                    break;
                case 2:
                    cameraUiWrapper.captureSessionHandler.SetPreviewParameter(CaptureRequestQcom.HDR10_VIDEO, CaptureRequestQcom.HDR10_VIDEO_PQ, false);
                    break;
            }
        }
    }
}
