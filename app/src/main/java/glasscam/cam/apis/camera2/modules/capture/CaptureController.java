package glasscam.cam.apis.camera2.modules.capture;

import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CaptureFailure;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.TotalCaptureResult;
import android.os.Build;
import android.view.Surface;

import androidx.annotation.RequiresApi;

import java.util.ArrayList;
import java.util.List;

import glasscam.GlassCamApplication;
import glasscam.cam.apis.camera2.modules.helper.RdyToSaveImg;
import glasscam.image.EmptyTask;
import glasscam.image.ImageManager;
import glasscam.image.ImageTask;
import glasscam.utils.Log;

@RequiresApi(api = Build.VERSION_CODES.LOLLIPOP)
public class CaptureController extends CameraCaptureSession.CaptureCallback
{
    private final String TAG = CaptureController.class.getSimpleName();
    private final List<StillImageCapture> imageCaptures;
    private final RdyToSaveImg rdyToSaveImg;
    protected ImageManager imageManager;

    public CaptureController(RdyToSaveImg rdyToSaveImg)
    {
        imageCaptures = new ArrayList<>();
        this.rdyToSaveImg = rdyToSaveImg;
        imageManager = GlassCamApplication.imageManager();
    }

    public List<StillImageCapture> getImageCaptures() {
        return imageCaptures;
    }

    public void add(StillImageCapture stillImageCapture)
    {
        imageCaptures.add(stillImageCapture);
    }

    public void clear()
    {
        for (StillImageCapture s:imageCaptures) {
            s.release();
        }
        imageCaptures.clear();
    }

    public Surface[] getSurfaces()
    {
        Surface[] surfaces = new Surface[imageCaptures.size()];
        for (int i = 0; i < imageCaptures.size();i++)
            surfaces[i] = imageCaptures.get(i).getSurface();
        return surfaces;
    }

    @Override
    public void onCaptureCompleted(CameraCaptureSession session, CaptureRequest request, TotalCaptureResult result) {
        Log.d(TAG, "onCaptureCompleted FrameNum:" +result.getFrameNumber());

        for(StillImageCapture imageCapture : imageCaptures) {
            imageCapture.setCaptureResult(result);
            ImageTask task = imageCapture.getSaveTask();
            imageCapture.resetTask();
            if (task != null && !(task instanceof EmptyTask)) {
                imageManager.putImageSaveTask(task);
                Log.d(TAG, "Put task to Queue");
            }
        }
        rdyToSaveImg.onRdyToSaveImg();
    }

    /** C24: without this a failed frame never ended its capture, so a series stayed marked running. */
    @Override
    public void onCaptureFailed(CameraCaptureSession session, CaptureRequest request, CaptureFailure failure) {
        Log.d(TAG, "onCaptureFailed reason:" + failure.getReason() + " imageCaptured:" + failure.wasImageCaptured());
        rdyToSaveImg.onCaptureFailed(failure.getReason() == CaptureFailure.REASON_FLUSHED);
    }
}
