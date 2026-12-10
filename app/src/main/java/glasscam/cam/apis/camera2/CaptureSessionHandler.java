package glasscam.cam.apis.camera2;

import android.annotation.TargetApi;
import android.graphics.Point;
import android.hardware.Camera;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraConstrainedHighSpeedCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraMetadata;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.TotalCaptureResult;
import android.hardware.camera2.params.InputConfiguration;
import android.hardware.camera2.params.MeteringRectangle;
import android.hardware.camera2.params.OutputConfiguration;
import android.os.Build;
import android.os.Handler;
import android.view.Surface;

import androidx.annotation.RequiresApi;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import camera2_hidden_keys.huawei.CaptureRequestHuawei;
import glasscam.GlassCamApplication;
import glasscam.cam.ActivityGlassCamMain;
import glasscam.cam.apis.basecamera.CameraWrapperInterface;
import glasscam.cam.ui.handler.UserMessageHandler;
import glasscam.settings.Frameworks;
import glasscam.settings.SettingKeys;
import glasscam.settings.SettingsManager;
import glasscam.utils.SharedBackgroundHandlerPool;
import glasscam.utils.DisplayUtil;
import glasscam.utils.Log;

/**
 * Created by troop on 16.03.2017.
 */

@RequiresApi(api = Build.VERSION_CODES.LOLLIPOP)
public class CaptureSessionHandler
{
    private final String TAG = CaptureSessionHandler.class.getSimpleName();
    private final List<Surface> surfaces;
    Handler sharedCameraBackground;
    public final Point displaySize;
    private CaptureRequest.Builder mPreviewRequestBuilder;
    private CaptureRequest.Builder mImageCaptureRequestBuilder;
    private CameraCaptureSession mCaptureSession;
    private final CameraWrapperInterface cameraUiWrapper;
    private final CameraHolderApi2 cameraHolderApi2;
    private final CameraValuesChangedCaptureCallback cameraBackroundValuesChangedListner;
    private boolean isHighSpeedSession = false;
    // Thread managed via SharedBackgroundHandlerPool (sharedCameraBackground)
    private final SettingsManager settingsManager;
    private final UserMessageHandler userMessageHandler;


    private boolean captureSessionOpen = false;

    /** Physical camera id to pin preview+capture to (OutputConfiguration.setPhysicalCameraId),
     *  or null for the logical camera's default fusion behaviour. Set via
     *  PhysicalCameraModeApi2; read by CreateCaptureSession() when it builds the session's
     *  OutputConfigurations. */
    private String physicalCameraId = null;

    public void SetPhysicalCameraId(String physicalCameraId)
    {
        Log.d(TAG, "SetPhysicalCameraId: " + physicalCameraId);
        this.physicalCameraId = physicalCameraId;
    }

    CameraCaptureSession.StateCallback previewStateCallBackRestart = new CameraCaptureSession.StateCallback()
    {
        @Override
        public void onConfigured(CameraCaptureSession cameraCaptureSession)
        {
            Log.d(TAG, "onConfigured()");
            // The camera is already closed
            if (null == cameraHolderApi2.mCameraDevice)
            {
                return;
            }

            // When the session is ready, we start displaying the previewSize.
            mCaptureSession = cameraCaptureSession;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                Log.d(TAG,"reprocess session:" + mCaptureSession.isReprocessable());
            }

            try {
                // Finally, we start displaying the camera preview.

                mCaptureSession.setRepeatingRequest(mPreviewRequestBuilder.build(),
                        cameraBackroundValuesChangedListner, sharedCameraBackground);
                cameraUiWrapper.getParameterHandler().SetAppSettingsToParameters();

            } catch (CameraAccessException | IllegalStateException e) {
                Log.WriteEx(e);
            }
        }

        @Override
        public void onConfigureFailed(CameraCaptureSession cameraCaptureSession)
        {
            Log.d(TAG, "onConfigureFailed()");
            mCaptureSession = null;
        }

        @Override
        public void onReady( CameraCaptureSession session) {
            super.onReady(session);
            Log.d(TAG, "onReady()");
        }

        @Override
        public void onClosed( CameraCaptureSession session) {
            super.onClosed(session);
            Log.d(TAG, "onClosed()");
        }

        @Override
        public void onActive( CameraCaptureSession session) {
            super.onActive(session);
            Log.d(TAG, "onActive()");
        }

        @Override
        public void onSurfacePrepared( CameraCaptureSession session,  Surface surface) {
            super.onSurfacePrepared(session, surface);
            Log.d(TAG,"onSurfacePrepared");
        }
    };

    public CaptureSessionHandler(Camera2 cameraUiWrapper, CameraValuesChangedCaptureCallback cameraBackroundValuesChangedListner)
    {
        this.cameraUiWrapper = cameraUiWrapper;
        this.cameraHolderApi2 = cameraUiWrapper.getCameraHolder();
        this.settingsManager = GlassCamApplication.settingsManager();
        this.userMessageHandler = ActivityGlassCamMain.userMessageHandler();
        this.cameraBackroundValuesChangedListner = cameraBackroundValuesChangedListner;
        surfaces = new ArrayList<>();
        displaySize = DisplayUtil.getDisplaySize();
        sharedCameraBackground = SharedBackgroundHandlerPool.getInstance().requestHandler(TAG);
    }

    @Override
    protected void finalize() throws Throwable {
        SharedBackgroundHandlerPool.getInstance().releaseHandler(TAG);
    }

    public Point getDisplaySize()
    {
        return displaySize;
    }

    public void SetCaptureSession(CameraCaptureSession cameraCaptureSession)
    {
        if (mCaptureSession != null)
        {
            mCaptureSession.close();
            mCaptureSession = null;
        }
        mCaptureSession = cameraCaptureSession;
    }

    public void CreatePreviewRequestBuilder()
    {
        if (cameraHolderApi2 == null || cameraHolderApi2.mCameraDevice == null)
            return;
        try {
            String template = settingsManager.get(SettingKeys.PREVIEW_TEMPLATE).get();
            mPreviewRequestBuilder = cameraHolderApi2.mCameraDevice.createCaptureRequest(getCameraTemplate(template));
            try {
                if (settingsManager.getFrameWork() == Frameworks.HuaweiCamera2Ex)
                    mPreviewRequestBuilder.set(CaptureRequestHuawei.HUAWEI_CAMERA_FLAG, (byte) 1);
            }
            catch (IllegalArgumentException ex)
            {
                Log.WriteEx(ex);
            }
        } catch (CameraAccessException ex) {
            Log.WriteEx(ex);
        }
    }

    public void CreateZSLRequestBuilder()
    {
        Log.d(TAG,"create zsl request");
        if (cameraHolderApi2 == null || cameraHolderApi2.mCameraDevice == null)
            return;
        try {
            mPreviewRequestBuilder = cameraHolderApi2.mCameraDevice.createCaptureRequest(CameraDevice.TEMPLATE_ZERO_SHUTTER_LAG);
        } catch (CameraAccessException ex) {
            Log.WriteEx(ex);
        }
    }

    @RequiresApi(api = Build.VERSION_CODES.M)
    public CaptureRequest.Builder createReprocessRequest(TotalCaptureResult result)
    {
        try {
            return cameraHolderApi2.mCameraDevice.createReprocessCaptureRequest(result);
        } catch (CameraAccessException e) {
            e.printStackTrace();
        }
        return null;
    }

    public void createImageCaptureRequestBuilder()
    {
        if (cameraHolderApi2 == null || cameraHolderApi2.mCameraDevice == null)
            return;
        try {
            String template = settingsManager.get(SettingKeys.CAPTURE_TEMPLATE).get();
            mImageCaptureRequestBuilder = cameraHolderApi2.mCameraDevice.createCaptureRequest(getCameraTemplate(template));
            if (settingsManager.getFrameWork() == Frameworks.HuaweiCamera2Ex)
                mImageCaptureRequestBuilder.set(CaptureRequestHuawei.HUAWEI_CAMERA_FLAG,(byte)1);
        } catch (CameraAccessException ex) {
            Log.WriteEx(ex);
        }
    }

    public void setImageCaptureSurface(Surface surface)
    {
        mImageCaptureRequestBuilder.addTarget(surface);
    }


    /*public SurfaceTexture getSurfaceTexture()
    {
        return cameraHolderApi2.textureView.getSurfaceTexture();
    }*/

    public void AddSurface(Surface surface, boolean addtoPreviewRequestBuilder)
    {
        Log.d(TAG, "AddSurface is null:" + (surface == null) );
        if (surfaces.contains(surface))
            return;
        surfaces.add(surface);
        if (addtoPreviewRequestBuilder)
        {
            if (mPreviewRequestBuilder == null)
                CreatePreviewRequestBuilder();
            mPreviewRequestBuilder.addTarget(surface);
        }
    }

    public void RemoveSurface(Surface surface)
    {
        Log.d(TAG, "RemoveSurface");
        surfaces.remove(surface);
        try {
            if (mPreviewRequestBuilder != null)
                mPreviewRequestBuilder.removeTarget(surface);
        }
        catch (NullPointerException ex)
        {
            Log.WriteEx(ex);
        }
    }


    public void Clear()
    {
        Log.d(TAG, "Clear");
        if (mPreviewRequestBuilder != null)
            for (Surface s: surfaces)
                mPreviewRequestBuilder.removeTarget(s);
            mPreviewRequestBuilder = null;
        if (mImageCaptureRequestBuilder != null)
            for (Surface s: surfaces)
                mImageCaptureRequestBuilder.removeTarget(s);
            mImageCaptureRequestBuilder = null;
        surfaces.clear();

    }

    @RequiresApi(api = Build.VERSION_CODES.P)
    public void CreateCaptureSession()
    {
        Log.d(TAG, "CreateCaptureSession:");
        if(cameraHolderApi2.mCameraDevice == null)
            return;
        isHighSpeedSession = false;

        cameraBackroundValuesChangedListner.setWaitForFirstFrame();
        try {
            cameraHolderApi2.mCameraDevice.createCaptureSessionByOutputConfigurations(
                    buildOutputConfigurations(), previewStateCallBackRestart, sharedCameraBackground);
        } catch (Exception  ex) {
            Log.WriteEx(ex);
        }
        captureSessionOpen = true;
    }

    /** Builds one OutputConfiguration per target surface, tagging each with
     *  physicalCameraId when a specific physical sensor is pinned (see
     *  SetPhysicalCameraId). physicalCameraId == null is the same as never calling
     *  setPhysicalCameraId() at all - the logical camera's own fusion decides, which
     *  is the existing default behaviour. */
    @RequiresApi(api = Build.VERSION_CODES.P)
    private List<OutputConfiguration> buildOutputConfigurations()
    {
        List<OutputConfiguration> outputConfigurations = new ArrayList<>(surfaces.size());
        for (Surface surface : surfaces)
        {
            OutputConfiguration config = new OutputConfiguration(surface);
            if (physicalCameraId != null)
            {
                try {
                    config.setPhysicalCameraId(physicalCameraId);
                } catch (IllegalArgumentException | IllegalStateException ex) {
                    // Surface/format isn't valid for that physical stream on this device -
                    // fall back to the logical (unpinned) stream rather than failing the
                    // whole session.
                    Log.WriteEx(ex);
                }
            }
            outputConfigurations.add(config);
        }
        return outputConfigurations;
    }

    @RequiresApi(api = Build.VERSION_CODES.M)
    public void CreateReprocessCaptureSession(int width, int height, int format)
    {
        Log.d(TAG, "CreateReprocessCaptureSession:");
        if(cameraHolderApi2.mCameraDevice == null)
            return;
        isHighSpeedSession = false;

        cameraBackroundValuesChangedListner.setWaitForFirstFrame();
        Log.d(TAG,"surfaces size:" +surfaces.size());
        try {

            cameraHolderApi2.mCameraDevice.createReprocessableCaptureSession(new InputConfiguration(width, height, format),surfaces, previewStateCallBackRestart, sharedCameraBackground);
        } catch (Exception  ex) {
            Log.WriteEx(ex);
        }
        captureSessionOpen = true;
    }

    @RequiresApi(api = Build.VERSION_CODES.N)
    public void CreateCustomCaptureSession(int OPMODE)
    {
        Log.d(TAG, "CreateCustomCaptureSession:");
        if(cameraHolderApi2.mCameraDevice == null)
            return;
        isHighSpeedSession = false;

        cameraBackroundValuesChangedListner.setWaitForFirstFrame();
        try {
            List<OutputConfiguration> outputConfigurations = new ArrayList<>(surfaces.size());
            for (Surface surface : surfaces)
            {
                outputConfigurations.add(new OutputConfiguration(surface));
            }
            createCustomCaptureSession(cameraHolderApi2.mCameraDevice,null,outputConfigurations, OPMODE,previewStateCallBackRestart,sharedCameraBackground);


        } catch (Exception  ex) {
            Log.WriteEx(ex);
        }
        captureSessionOpen = true;
    }


    @RequiresApi(api = Build.VERSION_CODES.M)
    private void createCustomCaptureSession(CameraDevice cdv,InputConfiguration var1, List<OutputConfiguration> var2, int var3, CameraCaptureSession.StateCallback var4, Handler var5)
    {
        try {
            Method ccreateCustomCaptureSession = CameraDevice.class.getMethod("createCustomCaptureSession",InputConfiguration.class,
                    List.class,Integer.TYPE,CameraCaptureSession.StateCallback.class,Handler.class);
            ccreateCustomCaptureSession.invoke(cdv,var1,var2,var3,var4,var5);

        }catch (NoSuchMethodException e)
        {
            Log.WriteEx(e);
        } catch (IllegalAccessException e) {

            Log.WriteEx(e);
        } catch (InvocationTargetException e) {
            Log.WriteEx(e);
        }
    }


    @TargetApi(Build.VERSION_CODES.M)
    public void CreateHighSpeedCaptureSession(CameraCaptureSession.StateCallback customCallback)
    {
        Log.d(TAG,"CreateHighspeedCaptureSession");
        if(cameraHolderApi2.mCameraDevice == null)
            return;
        isHighSpeedSession = true;
        //cameraUiWrapper.cameraBackroundValuesChangedListner.setWaitForFirstFrame();
        Log.d(TAG, "CreateCaptureSession: Surfaces Count:" + surfaces.size());
        try {
            cameraHolderApi2.mCameraDevice.createConstrainedHighSpeedCaptureSession(surfaces, customCallback, sharedCameraBackground);
        } catch (CameraAccessException | SecurityException ex) {
            Log.WriteEx(ex);
        }
        captureSessionOpen = true;
    }


    @RequiresApi(api = Build.VERSION_CODES.P)
    public void CreateCaptureSession(CameraCaptureSession.StateCallback customCallback)
    {
        Log.d(TAG, "CreateCaptureSessionWITHCustomCallback: Surfaces Count:" + surfaces.size());
        isHighSpeedSession = false;

        try {
            cameraHolderApi2.mCameraDevice.createCaptureSessionByOutputConfigurations(
                    buildOutputConfigurations(), customCallback, sharedCameraBackground);
        } catch (Exception ex) {
            Log.WriteEx(ex);
        }
        captureSessionOpen = true;
    }

    @RequiresApi(api = Build.VERSION_CODES.N)
    public void CreateCustomCaptureSession(int OPMODE,CameraCaptureSession.StateCallback customCallback)
    {
        Log.d(TAG, "CreateCaptureSessionWITHCustomCallback: Surfaces Count:" + surfaces.size());
        isHighSpeedSession = false;

        try {
            List<OutputConfiguration> outputConfigurations = new ArrayList<>(surfaces.size());
            for (Surface surface : surfaces)
            {
                outputConfigurations.add(new OutputConfiguration(surface));
            }
            createCustomCaptureSession(cameraHolderApi2.mCameraDevice,null,outputConfigurations, OPMODE,customCallback,sharedCameraBackground);

        } catch (Exception ex) {
            Log.WriteEx(ex);
        }
        captureSessionOpen = true;
    }

    public void StopRepeatingCaptureSession()
    {
        Log.d(TAG, "StopRepeatingCaptureSession");
        if (mCaptureSession != null) {
            try {
                mCaptureSession.stopRepeating();
            } catch (CameraAccessException | java.lang.SecurityException ex) {
                Log.WriteEx(ex);
                mCaptureSession = null;
            } catch (IllegalStateException ex) {
                Log.WriteEx(ex);
                mCaptureSession = null;
            }
        }
    }


    public void CancelRepeatingCaptureSession()
    {
        Log.d(TAG,"CancelRepeatingCaptureSession");

        if (mCaptureSession != null)
            try {
                mCaptureSession.abortCaptures();
            } catch (CameraAccessException | SecurityException ex) {
                Log.WriteEx(ex);
                mCaptureSession = null;
            }
            catch (IllegalStateException ex)
            {
                Log.WriteEx(ex);
                mCaptureSession = null;
            }
    }

    public void StartRepeatingCaptureSession()
    {
        //Log.d(TAG, "StartRepeatingCaptureSession Surface:" +surfaces.size());
        if (mCaptureSession == null || surfaces.size() == 0)
            return;
        try {
            mCaptureSession.setRepeatingRequest(mPreviewRequestBuilder.build(), cameraBackroundValuesChangedListner,
                    sharedCameraBackground);
        } catch (CameraAccessException ex) {
            Log.WriteEx(ex);
        }
        catch (IllegalArgumentException ex)
        {
            Log.WriteEx(ex);
        }
        catch (IllegalStateException ex)
        {
            Log.WriteEx(ex);
        }

    }

    public void StartRepeatingCaptureSession(CameraCaptureSession.CaptureCallback listener)
    {
        Log.d(TAG, "StartRepeatingCaptureSession with Custom CaptureCallback");
        if (mCaptureSession == null)
            return;
        try {
            mCaptureSession.setRepeatingRequest(mPreviewRequestBuilder.build(), listener,
                    sharedCameraBackground);
        } catch (CameraAccessException ex) {
            Log.WriteEx(ex);
        }catch (IllegalArgumentException ex)
        {
            Log.WriteEx(ex);
        }
        catch (IllegalStateException ex)
        {
            Log.WriteEx(ex);
        }
    }

    @TargetApi(Build.VERSION_CODES.M)
    public void StartHighspeedCaptureSession()
    {
        Log.d(TAG, "StartHighspeedSession");
        if (mCaptureSession == null || !isHighSpeedSession)
            return;
        try {
            CameraConstrainedHighSpeedCaptureSession session = (CameraConstrainedHighSpeedCaptureSession)mCaptureSession;
            List<CaptureRequest> capList =  session.createHighSpeedRequestList(mPreviewRequestBuilder.build());

            mCaptureSession.setRepeatingBurst(capList, cameraBackroundValuesChangedListner, sharedCameraBackground);
        } catch (CameraAccessException ex) {
            Log.WriteEx(ex);
            userMessageHandler.sendMSG(ex.getLocalizedMessage(),false);
        }catch (IllegalArgumentException ex)
        {
            Log.WriteEx(ex);
        }
        catch (IllegalStateException ex)
        {
            Log.WriteEx(ex);
        }
    }

    public void capture()
    {
        Log.d(TAG,"capture");
        if(isHighSpeedSession)
            return;
        try {
            mCaptureSession.capture(mPreviewRequestBuilder.build(),cameraBackroundValuesChangedListner,sharedCameraBackground);
        } catch (CameraAccessException | NullPointerException e) {
            e.printStackTrace();
        }catch (IllegalArgumentException ex)
        {
            Log.WriteEx(ex);
        }
        catch (IllegalStateException ex)
        {
            Log.WriteEx(ex);
        }
    }

    public void captureReprocess(CaptureRequest request,CameraCaptureSession.CaptureCallback listener)
    {
        try {
            mCaptureSession.capture(request,listener,sharedCameraBackground);
        } catch (CameraAccessException | NullPointerException e) {
            e.printStackTrace();
        }catch (IllegalArgumentException ex)
        {
            Log.WriteEx(ex);
        }
        catch (IllegalStateException ex)
        {
            Log.WriteEx(ex);
        }
    }

    /** @return whether the frame was sent; when it was not, no callback will come for it (C24) */
    public boolean StartImageCapture(CameraCaptureSession.CaptureCallback listener)
    {
        Log.d(TAG,"StartImageCapture");
        try {

            mCaptureSession.capture(mImageCaptureRequestBuilder.build(),listener,sharedCameraBackground);
            return true;
        } catch (CameraAccessException ex) {
            Log.WriteEx(ex);
        }catch (IllegalArgumentException ex)
        {
            Log.WriteEx(ex);
        }
        catch (IllegalStateException ex)
        {
            Log.WriteEx(ex);
        }
        catch (NullPointerException ex)
        {
            Log.WriteEx(ex);
        }
        return false;
    }


    public void cancelCapture()
    {
        Log.d(TAG,"cancelCapture");
        try {
            mCaptureSession.abortCaptures();
        } catch (CameraAccessException | NullPointerException e) {
            Log.WriteEx(e);
        }catch (IllegalArgumentException ex)
        {
            Log.WriteEx(ex);
        }
        catch (IllegalStateException ex)
        {
            Log.WriteEx(ex);
        }
    }

    public void CloseCaptureSession()
    {
        Log.d(TAG, "CloseCaptureSession");

        captureSessionOpen = false;

        if (mCaptureSession == null)
        {
            Log.d(TAG,"CaptureSession is null");
            return;
        }
        try
        {
            mCaptureSession.close();
            Clear();
        }
        catch (NullPointerException ex)
        {
            Log.WriteEx(ex);
        }
        mCaptureSession = null;
    }

    /**
     * What the preview request gets for a value. Noise reduction Off applies to the photo only: the
     * preview runs at Fast, because on the OnePlus 6T an Off preview keeps delivering frames but shows a
     * frozen, smeared image (owner, fresh-eyes 2026-09-28; SPEC C14). Every other value passes through.
     */
    @SuppressWarnings("unchecked")
    private <T> T previewValue(CaptureRequest.Key<T> key, T value)
    {
        if (CaptureRequest.NOISE_REDUCTION_MODE.equals(key) && value instanceof Integer
                && (Integer) value == CaptureRequest.NOISE_REDUCTION_MODE_OFF && deviceOffersFastNoiseReduction())
            return (T) Integer.valueOf(CaptureRequest.NOISE_REDUCTION_MODE_FAST);
        return value;
    }

    private boolean deviceOffersFastNoiseReduction()
    {
        if (cameraHolderApi2 == null || cameraHolderApi2.characteristics == null)
            return false;
        int[] modes = cameraHolderApi2.characteristics.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES);
        if (modes == null)
            return false;
        for (int m : modes)
            if (m == CaptureRequest.NOISE_REDUCTION_MODE_FAST)
                return true;
        return false;
    }

    public <T> void SetParameterRepeating(CaptureRequest.Key<T> key, T value, boolean setToCamera)
    {
        /*if (key != null && value != null)
            Log.d(TAG," SetParameterRepeating(" + key.getName() + " " + value+")");*/
        if (mPreviewRequestBuilder == null )
            return;
        mPreviewRequestBuilder.set(key,previewValue(key,value));
        if (mImageCaptureRequestBuilder != null)
            mImageCaptureRequestBuilder.set(key,value);
        if (setToCamera)
        {
            if (isHighSpeedSession)
                StartHighspeedCaptureSession();
            else
                StartRepeatingCaptureSession();
        }
    }

    public <T> void SetPreviewParameterRepeating(CaptureRequest.Key<T> key, T value, boolean apply)
    {
        Log.d(TAG,"SetPreviewParameterRepeating( CaptureRequest.Key<T> key, T value, boolean apply)");
        if (mPreviewRequestBuilder == null )
            return;
        Log.d(TAG, "Set :" + key.getName() + " to " + value);
        mPreviewRequestBuilder.set(key,previewValue(key,value));
        if (apply) {
            if (isHighSpeedSession)
                StartHighspeedCaptureSession();
            else
                StartRepeatingCaptureSession();
        }
    }

    public <T> void SetPreviewParameter(CaptureRequest.Key<T> key, T value ,boolean setToCamera)
    {
        if (mPreviewRequestBuilder == null || mCaptureSession == null)
            return;
        Log.d(TAG, "SetPreviewParameter :" + key.getName() + " to " + value);
        mPreviewRequestBuilder.set(key,previewValue(key,value));
        if (setToCamera)
            try {
                mCaptureSession.capture(mPreviewRequestBuilder.build(), cameraBackroundValuesChangedListner,
                        null);
            } catch (CameraAccessException ex) {
                Log.WriteEx(ex);
            }
            catch (IllegalArgumentException ex)
            {
                Log.WriteEx(ex);
            }
            catch (IllegalStateException ex)
            {
                Log.WriteEx(ex);
            }
    }


    public <T> void SetParameterRepeating(CaptureRequest.Key<T> key, T value, CameraCaptureSession.CaptureCallback captureCallback)
    {
        if (mPreviewRequestBuilder == null )
            return;
        Log.d(TAG, "SetParameterRepeating :" + key.getName() + " to " + value);
        mPreviewRequestBuilder.set(key,previewValue(key,value));
        if (mImageCaptureRequestBuilder != null)
            mImageCaptureRequestBuilder.set(key,value);
        StartRepeatingCaptureSession(captureCallback);
    }

    public <T> void SetParameter( CaptureRequest.Key<T> key, T value)
    {
        if (mPreviewRequestBuilder == null|| mCaptureSession == null)
            return;
        Log.d(TAG, "SetParameter :" + key.getName() + " to " + value);
        mPreviewRequestBuilder.set(key,previewValue(key,value));
        if (isHighSpeedSession)
            StartHighspeedCaptureSession();
        else {
            if (mImageCaptureRequestBuilder != null)
                mImageCaptureRequestBuilder.set(key, value);
            if (!captureSessionOpen) {
                Log.d(TAG, "capturesession is not open");
                return;
            }
            try {
                mCaptureSession.capture(mPreviewRequestBuilder.build(), cameraBackroundValuesChangedListner,
                        sharedCameraBackground);
            } catch (CameraAccessException ex) {
                Log.WriteEx(ex);
            }
            catch (IllegalArgumentException ex)
            {
                Log.WriteEx(ex);
            }
            catch (IllegalStateException ex)
            {
                Log.WriteEx(ex);
            }
        }
    }

    public <T> void SetCaptureParameter( CaptureRequest.Key<T> key, T value)
    {
        if (mImageCaptureRequestBuilder == null|| mCaptureSession == null)
            return;
        Log.d(TAG, "SetSetCaptureParameter :" + key.getName() + " to " + value);
        mImageCaptureRequestBuilder.set(key,value);
    }

    public <T> T getPreviewParameter(CaptureRequest.Key<T> key)
    {
        if (mPreviewRequestBuilder == null)
            return null;
        return mPreviewRequestBuilder.get(key);
    }

    public <T> T getImageCaptureParameter(CaptureRequest.Key<T> key)
    {
        if (mImageCaptureRequestBuilder == null)
            return null;
        return mImageCaptureRequestBuilder.get(key);
    }


    public void StartAePrecapture()
    {
        sendTriggers(true, false);
    }

    /**
     * C25: a trigger is one frame's request. START goes out with a single capture and the preview
     * builder is back to IDLE after it; every later build() snapshots the builder, so until 4.3.108
     * a START left in it restarted precapture (or AF) on the following frames (audit D5).
     */
    public void sendTriggers(boolean aePrecapture, boolean afStart)
    {
        if (mPreviewRequestBuilder == null)
            return;
        if (aePrecapture)
            mPreviewRequestBuilder.set(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER, CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER_START);
        if (afStart)
            mPreviewRequestBuilder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START);
        capture();
        if (aePrecapture)
            mPreviewRequestBuilder.set(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER, CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER_IDLE);
        if (afStart)
            mPreviewRequestBuilder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE);
    }

    public void SetFocusArea(MeteringRectangle[] value)
    {
        if (cameraBackroundValuesChangedListner.isAF_Locked())
            SetPreviewParameter(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_CANCEL,true);
        if (isHighSpeedSession && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M)
        {
            SetPreviewParameter(CaptureRequest.CONTROL_AF_REGIONS,value,true);
            SetPreviewParameter(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START,true);
            try {
                CameraConstrainedHighSpeedCaptureSession session = null;
                session = (CameraConstrainedHighSpeedCaptureSession)mCaptureSession;
                List<CaptureRequest> capList =  session.createHighSpeedRequestList(mPreviewRequestBuilder.build());

                mCaptureSession.captureBurst(capList, cameraBackroundValuesChangedListner, sharedCameraBackground);
            } catch (CameraAccessException ex) {
                Log.WriteEx(ex);
                userMessageHandler.sendMSG(ex.getLocalizedMessage(),false);
            }catch (IllegalArgumentException ex)
            {
                Log.WriteEx(ex);
            }
            catch (IllegalStateException ex)
            {
                Log.WriteEx(ex);
            }
            // C25: the burst carried START; the repeating burst built later must not
            mPreviewRequestBuilder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_IDLE);
        }
        else {
            cameraBackroundValuesChangedListner.setWaitForFocusLock(true);
            SetPreviewParameter(CaptureRequest.CONTROL_AF_REGIONS,value,false);
            SetPreviewParameter(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START,true);
            SetPreviewParameterRepeating(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_IDLE,true);
        }
    }

    public void setMeteringArea(MeteringRectangle[] value)
    {
        // C25: AE meters the new regions by itself; until 4.3.108 a repeating PRECAPTURE_TRIGGER_START
        // went into the preview and still requests here, so every later frame and still restarted precapture
        SetParameterRepeating(CaptureRequest.CONTROL_AE_REGIONS,value,true);
    }

    public CaptureRequest getCaptureRequest()
    {
        return mPreviewRequestBuilder.build();
    }

    //"StillCapture","Record","VideoSnapshot","ZeroShutterLag","Manual"
    private int getCameraTemplate(String s)
    {
        if (s.equals("StillCapture"))
            return CameraDevice.TEMPLATE_STILL_CAPTURE;
        if (s.equals("Record"))
            return CameraDevice.TEMPLATE_RECORD;
        if (s.equals("VideoSnapshot"))
            return CameraDevice.TEMPLATE_VIDEO_SNAPSHOT;
        if (s.equals("ZeroShutterLag"))
            return CameraDevice.TEMPLATE_ZERO_SHUTTER_LAG;
        if (s.equals("Manual"))
            return CameraDevice.TEMPLATE_MANUAL;
        else
            return CameraDevice.TEMPLATE_PREVIEW;

    }

}
