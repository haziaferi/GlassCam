package glasscam.cam.apis.camera1.modules;

import android.os.Handler;

import com.hazia.glasscam.R;

import java.util.ArrayList;
import java.util.List;

import glasscam.GlassCamApplication;
import glasscam.cam.apis.basecamera.modules.IntervalHandler;
import glasscam.cam.apis.camera1.Camera1;
import glasscam.cam.apis.camera2.modules.IntervalApi2;
import glasscam.file.holder.BaseHolder;
import glasscam.utils.Log;

public class IntervalModuleCamera1 extends PictureModule implements IntervalHandler.SuperDoWork {

    protected final IntervalHandler intervalHandler;
    protected   final String TAG  = IntervalApi2.class.getSimpleName();
    private volatile boolean module_isWorking;
    private final List<BaseHolder> files =new ArrayList<BaseHolder>();

    public IntervalModuleCamera1(Camera1 cameraUiWrapper, Handler mBackgroundHandler, Handler mainHandler) {
        super(cameraUiWrapper, mBackgroundHandler, mainHandler);
        name = GlassCamApplication.getStringFromRessources(R.string.module_interval);
        intervalHandler = new IntervalHandler(this);
    }

    @Override
    public String ShortName() {
        return "Int";
    }

    @Override
    public String LongName() {
        return "Interval";
    }

    @Override
    public void InitModule() {
        super.InitModule();
        Log.d(TAG, "Init");
        module_isWorking = false;
        intervalHandler.Init();
        //changeCaptureState(ModuleHandlerAbstract.CaptureStates.continouse_capture_stop);
    }
    @Override
    public void DestroyModule() {
        Log.d(TAG, "Destroy");
        intervalHandler.Destroy();
    }

    @Override
    public void DoWork()
    {
        if (!module_isWorking)
        {
            Log.d(TAG, "StartInterval");
            module_isWorking = true;
            files.clear();
            intervalHandler.StartInterval();
            //changeCaptureState(ModuleHandlerAbstract.CaptureStates.continouse_capture_start);
        } else {
            Log.d(TAG, "Stop Interval");

            intervalHandler.CancelInterval();
            BaseHolder[] file = new BaseHolder[files.size()];
            files.toArray(file);
            fireOnWorkFinish(file);
            if (module_isWorking)
            {
                Log.d(TAG, "changeWorkstate to cont_capture_stop_while_working");
                //changeCaptureState(ModuleHandlerAbstract.CaptureStates.cont_capture_stop_while_working);
            }
            else {
                Log.d(TAG, "changeWorkstate to cont_capture_stop_while_notworking");
                //changeCaptureState(ModuleHandlerAbstract.CaptureStates.cont_capture_stop_while_notworking);
            }
            module_isWorking = false;
        }
    }

    @Override
    public void SuperDoTheWork() {
        super.DoWork();
    }

    @Override
    public boolean isWorking() {
        return super.isWorking;
    }

    @Override
    public boolean isCaptureRunning() {
        // C24: a single frame's isWorking stays set when the camera refuses it, so it is not read here
        return intervalHandler.IsWorking() || super.isCaptureRunning();
    }

    @Override
    public void IntervalCaptureIsDone() {
        // C24: the run ended on its own: the next press starts a new one instead of "stopping" (as Camera2)
        module_isWorking = false;
        BaseHolder[] file = new BaseHolder[files.size()];
        files.toArray(file);
        fireOnWorkFinish(file);
    }

    @Override
    public void internalFireOnWorkDone(BaseHolder file) {
        files.add(file);
        intervalHandler.notifyImageCaptured();
    }
}
