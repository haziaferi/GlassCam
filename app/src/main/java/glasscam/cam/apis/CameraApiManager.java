package glasscam.cam.apis;


import android.graphics.SurfaceTexture;
import android.os.Build;

import com.hazia.glasscam.R;


import glasscam.GlassCamApplication;
import glasscam.cam.apis.basecamera.CameraThreadHandler;
import glasscam.cam.apis.basecamera.CameraWrapperInterface;
import glasscam.cam.apis.camera1.Camera1;
import glasscam.cam.apis.camera2.Camera2;
import glasscam.cam.apis.featuredetector.CameraFeatureDetector;
import glasscam.cam.event.camera.CameraHolderEvent;
import glasscam.cam.event.camera.CameraHolderEventHandler;
import glasscam.cam.event.capture.CaptureStateChangedEvent;
import glasscam.cam.event.capture.CaptureStateChangedEventHandler;
import glasscam.cam.event.capture.CaptureStates;
import glasscam.cam.event.module.ModuleChangedEvent;
import glasscam.cam.event.module.ModuleChangedEventHandler;
import glasscam.cam.previewpostprocessing.Preview;
import glasscam.cam.previewpostprocessing.PreviewController;
import glasscam.settings.SettingKeys;
import glasscam.settings.SettingsManager;
import glasscam.utils.BackgroundHandlerThread;
import glasscam.utils.Log;

public class CameraApiManager<C extends CameraWrapperInterface> implements Preview.PreviewEvent {
    private final String TAG = CameraApiManager.class.getSimpleName();



    private BackgroundHandlerThread backgroundHandlerThread;
    private CameraThreadHandler cameraThreadHandler;
    private final SettingsManager settingsManager;
    private volatile C camera;   // written on the camera thread (switchCamera), read on the UI thread
    private boolean PreviewSurfaceRdy;
    private final PreviewController previewController;
    private final CaptureStateChangedEventHandler captureStateChangedEventHandler;
    private final CameraHolderEventHandler cameraHolderEventHandler;
    private final ModuleChangedEventHandler moduleChangedEventHandler;

    public CameraApiManager(SettingsManager settingsManager, PreviewController previewController)
    {
        this.settingsManager = settingsManager;
        this.previewController = previewController;
        captureStateChangedEventHandler = new CaptureStateChangedEventHandler();
        cameraHolderEventHandler = new CameraHolderEventHandler();
        moduleChangedEventHandler = new ModuleChangedEventHandler();
        previewController.setPreviewEventListner(this);
    }

    public void init()
    {
        Log.d(TAG,"Create camera BackgroundHandler");
        backgroundHandlerThread = new BackgroundHandlerThread(TAG);
        backgroundHandlerThread.create();
        cameraThreadHandler = new CameraThreadHandler(backgroundHandlerThread.getThread().getLooper());
    }

    public void clearEventListners()
    {
        cameraHolderEventHandler.clear();
        moduleChangedEventHandler.clear();
        captureStateChangedEventHandler.clear();
    }

    public void destroy()
    {
        Log.d(TAG,"Destroy camera BackgroundHandler");
        backgroundHandlerThread.destroy();
        CameraThreadHandler.close(cameraThreadHandler);   // B2: never another activity's handler
        cameraThreadHandler = null;
    }

    private void loadFeatureDetector() {
        Log.d(TAG, "Start FeatureDetector");
        // read before the flag is cleared: false on a first run (or after RESET), true on a version
        // bump - a bump keeps the user's choices (owner, 4.3.91), a first run seeds the defaults
        boolean firstRun = !settingsManager.getAreFeaturesDetected();
        settingsManager.setAreFeaturesDetected(false);
        new CameraFeatureDetector().detectFeatures(firstRun);
        switchCamera();
    }


    public void onResume()
    {
        CameraThreadHandler.install(cameraThreadHandler);   // B2: this activity's handler is the live one again
        C cam = camera;   // one read: switchCamera() replaces it on the camera thread
        Log.d(TAG, "onResume camera null:" + (cam == null) + " PreviewSurfaceRdy:" + PreviewSurfaceRdy + " cameraIsOpen:" + (cam != null && cam.isCameraOpen()));
        if (cam == null)
            switchCamera();   // B3: it starts the camera itself once loaded; no call on a null camera below
        if (!PreviewSurfaceRdy)
            changePreviewPostProcessing();
        else if (cam != null && !cam.isCameraOpen()) {
            Log.d(TAG, "startCameraAsync");
            CameraThreadHandler.startCameraAsync();
        }
    }

    public void  onPause()
    {
        Log.d(TAG, "onPause");
        if(camera != null
                && camera.getModuleHandler() != null
                && camera.getModuleHandler().getCurrentModule() != null
                && camera.getModuleHandler().getCurrentModule().ModuleName() != null
                && camera.getModuleHandler().getCurrentModule().ModuleName().equals(GlassCamApplication.getStringFromRessources(R.string.module_video))
                && camera.getModuleHandler().getCurrentModule().IsWorking())
            camera.getModuleHandler().getCurrentModule().DoWork();
        CameraThreadHandler.stopCameraAsync();
    }

    public void switchCamera()
    {
        backgroundHandlerThread.execute(new Runnable() {
            @Override
            public void run() {
                Log.d(TAG, "BackgroundHandler is null: " + (backgroundHandlerThread.getThread() == null) +
                        " features detected: " + settingsManager.getAreFeaturesDetected() + " app version changed: " + settingsManager.appVersionHasChanged());
                if ((!settingsManager.getAreFeaturesDetected() || settingsManager.appVersionHasChanged()))
                {
                    Log.d(TAG, "load featuredetector");
                    if (camera != null)
                        unloadCamera();
                    else if (!settingsManager.getAreFeaturesDetected())
                        settingsManager.setshowHelpOverlay(true);   // first run only, not every version bump (Batch 3)
                    loadFeatureDetector();
                }
                else
                {
                    unloadCamera();
                    String api = settingsManager.getCamApi();
                    switch (api) {
                        case SettingsManager.API_2:
                            Log.d(TAG, "load camera2");
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                                camera = (C) new Camera2();
                            }
                            break;
                        default:
                            Log.d(TAG, "load camera1");
                            camera = (C) new Camera1();
                            break;
                    }
                    CameraThreadHandler.setCameraInterface(camera);
                    cameraHolderEventHandler.setEventListner(camera);
                    camera.setCameraHolderEventHandler(cameraHolderEventHandler);
                    camera.setCaptureStateChangedEventHandler(captureStateChangedEventHandler);
                    camera.setModuleChangedEventHandler(moduleChangedEventHandler);
                    Log.d(TAG, "Camera Open:" + camera.isCameraOpen() + " Preview Rdy:"+ PreviewSurfaceRdy);
                    if (!camera.isCameraOpen() && PreviewSurfaceRdy)
                        CameraThreadHandler.startCameraAsync();
                }
            }
        });

    }

    public C getCamera()
    {
        return camera;
    }

    public void unloadCamera()
    {
        Log.d(TAG, "unloadCameraFragment");
        if (camera != null) {
            //kill the cam befor the fragment gets removed to make sure when
            //new cameraFragment gets created and its texture view is created the cam get started
            //when its done in textureview/surfaceview destroy method its already to late and we get a security ex lack of privilege
            camera.stopCamera();
            //CameraThreadHandler.stopCameraAsync();

            cameraHolderEventHandler.removeEventListner(camera);
            camera.setCameraHolderEventHandler(null);
            CameraThreadHandler.setCameraInterface(null);
        }
    }

    public void runFeatureDetector() {
        unloadCamera();
        boolean legacy = settingsManager.get(SettingKeys.OPEN_CAMERA_1_LEGACY).get();
        boolean showHelpOverlay = settingsManager.getShowHelpOverlay();
        String theme = settingsManager.get(SettingKeys.THEME).get();
        settingsManager.RESET();
        settingsManager.get(SettingKeys.OPEN_CAMERA_1_LEGACY).set(legacy);
        settingsManager.setshowHelpOverlay(showHelpOverlay);
        settingsManager.get(SettingKeys.THEME).set(theme);
        switchCamera();
    }

    public void changePreviewPostProcessing()
    {
        Log.d(TAG,"changePreviewPostProcessing()");
        PreviewSurfaceRdy = false;
        //CameraThreadHandler.stopCameraAsync();
        //previewController.setPreviewEventListner(null);
        previewController.changePreviewPostProcessing();
        //previewController.setPreviewEventListner(this);
    }

    @Override
    public void onPreviewAvailable(SurfaceTexture surface, int width, int height) {
        Log.d(TAG,"onPreviewAvailable");
        PreviewSurfaceRdy = true;
        C cam = camera;
        if (cam != null && !cam.isCameraOpen())
            CameraThreadHandler.startCameraAsync();
        else
            CameraThreadHandler.initCameraAsync();
    }

    @Override
    public void onPreviewSizeChanged(SurfaceTexture surface, int width, int height) {
        Log.d(TAG,"onPreviewSizeChanged " +width + "/" + height);
    }

    @Override
    public boolean onPreviewDestroyed(SurfaceTexture surface) {
        Log.d(TAG,"onPreviewDestroyed");
        PreviewSurfaceRdy = false;
        return false;
    }

    @Override
    public void onPreviewUpdated(SurfaceTexture surface) {
        Log.d(TAG,"onPreviewUpdated");
    }

    public void addEventListner(CameraHolderEvent event)
    {
        Log.d(TAG,"addEventListner " + event.getClass().getSimpleName());
        cameraHolderEventHandler.setEventListner(event);
    }

    public void removeEventListner(CameraHolderEvent event)
    {
        Log.d(TAG,"removeEventListner " + event.getClass().getSimpleName());
        cameraHolderEventHandler.removeEventListner(event);
    }

    public void addCaptureStateChangedEventListner(CaptureStateChangedEvent listner)
    {
        captureStateChangedEventHandler.setEventListner(listner);
    }

    public void removeCaptureStateChangedListner(CaptureStateChangedEvent listner)
    {
        captureStateChangedEventHandler.removeEventListner(listner);
    }

    // For capture states the UI raises itself (the shutter's self-timer): every capture-state
    // listener hears them, the info pill's elapsed time among them (SPEC C6). Until 4.3.103 the
    // shutter kept selftimerstart/selftimerstop to its own animation.
    public void fireCaptureState(CaptureStates state)
    {
        captureStateChangedEventHandler.fireCaptureStateChangedEvent(state);
    }

    public void addModuleChangedEventListner(ModuleChangedEvent listner)
    {
        moduleChangedEventHandler.setEventListner(listner);
    }

    public void removeModuleChangedEventListner(ModuleChangedEvent listner)
    {
        moduleChangedEventHandler.removeEventListner(listner);
    }
}
