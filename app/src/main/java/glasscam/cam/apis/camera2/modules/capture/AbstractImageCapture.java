package glasscam.cam.apis.camera2.modules.capture;

import android.hardware.camera2.CaptureResult;
import android.media.Image;
import android.media.ImageReader;
import android.os.Build;
import android.util.Log;
import android.os.Handler;
import android.util.Size;
import android.view.Surface;

import androidx.annotation.RequiresApi;

import glasscam.image.ImageTask;
import glasscam.utils.SharedBackgroundHandlerPool;

@RequiresApi(api = Build.VERSION_CODES.LOLLIPOP)
public abstract class AbstractImageCapture implements ImageCaptureInterface {

    private final String TAG = AbstractImageCapture.class.getSimpleName();
    protected final int max_images;
    private final ImageReader imageReader;
    Handler sharedCameraBackground;
    private boolean setToPreview = false;
    protected Image image;
    protected CaptureResult result;
    protected ImageTask task;


    public AbstractImageCapture(Size size, int format, boolean setToPreview, int max_images)
    {
        sharedCameraBackground = SharedBackgroundHandlerPool.getInstance().requestHandler("AbstractImageCapture");
        this.setToPreview = setToPreview;
        this.max_images = max_images;
        imageReader = ImageReader.newInstance(size.getWidth(),size.getHeight(),format,max_images);
        imageReader.setOnImageAvailableListener(this,sharedCameraBackground);
    }

    /**
     * D8: Images that save tasks still hold. The reader has max_images buffers, and a burst of RAW
     * frames handed to slow DNG saves used them all, so acquireLatestImage threw on the 6th frame.
     */
    private int imagesHeldByTasks;
    private final Object heldLock = new Object();

    /** Wraps a task that keeps this reader's Image until it has run (closed or not, it is done). */
    protected ImageTask holdingImage(final ImageTask inner) {
        synchronized (heldLock) {
            imagesHeldByTasks++;
        }
        return new ImageTask() {
            @Override
            public boolean process() {
                return inner.process();
            }

            @Override
            public void run() {
                try {
                    super.run();
                } finally {
                    synchronized (heldLock) {
                        imagesHeldByTasks--;
                        heldLock.notifyAll();
                    }
                }
            }
        };
    }

    /**
     * Waits until the reader can hand out the next frame's Image (one buffer kept free), at most
     * timeoutMs; false when it timed out and the next acquire may still fail.
     */
    public boolean awaitFreeImage(long timeoutMs) {
        synchronized (heldLock) {
            long deadline = System.currentTimeMillis() + timeoutMs;
            while (imagesHeldByTasks >= max_images - 1) {
                long left = deadline - System.currentTimeMillis();
                if (left <= 0)
                    return false;
                try {
                    heldLock.wait(left);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
            return true;
        }
    }

    /** How long getSaveTask waits for a frame's image once its result is in. */
    private static final long SAVE_TASK_WAIT_MS = 10000;
    private boolean released;

    /**
     * Ends one frame: the task and the frame's result both go (ST9). Until 4.3.105 only the task
     * did, so an image that arrived before its own result was paired with the previous frame's
     * result, and the DNG carried the previous frame's exposure, ISO and neutral.
     */
    public void resetTask()
    {
        synchronized (this) {
            task = null;
            result = null;
        }
    }

    @Override
    public ImageTask getSaveTask() {
        synchronized (this) {
            // a wake-up without a task (an image held back for its own result) waits on
            long deadline = System.currentTimeMillis() + SAVE_TASK_WAIT_MS;
            while (task == null && !released) {
                long left = deadline - System.currentTimeMillis();
                if (left <= 0) {
                    Log.d(TAG, "no image for this result in " + SAVE_TASK_WAIT_MS + " ms");
                    break;
                }
                Log.d(TAG, "Task is null wait");
                try {
                    this.wait(left);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            return task;
        }
    }

    /** True where the task reads the capture result (DNG metadata): pair image and result by timestamp. */
    protected boolean pairsResultByTimestamp() {
        return false;
    }

    /**
     * ST9: an image and a result are one frame only when the result's SENSOR_TIMESTAMP equals the
     * image's timestamp (documented equal for ImageReader outputs). An older image is dropped; an
     * older result is dropped and the image waits for its own.
     */
    private void dropMismatchedPair() {
        if (!pairsResultByTimestamp() || image == null || result == null)
            return;
        Long resultTs = result.get(CaptureResult.SENSOR_TIMESTAMP);
        if (resultTs == null || resultTs == image.getTimestamp())
            return;
        Log.d(TAG, "image " + image.getTimestamp() + " is not the result's frame " + resultTs);
        if (image.getTimestamp() < resultTs) {
            image.close();
            image = null;
        } else {
            result = null;
        }
    }

    @Override
    public Surface getSurface()
    {
        return imageReader.getSurface();
    }

    @Override
    public void onImageAvailable(ImageReader reader) {
        Log.d(TAG,"onImageAvailable");
        synchronized (this)
        {
            Image next = reader.acquireLatestImage();
            if (next == null)
                return;
            // an image still held here was never paired; replaced without a close it stayed
            // acquired and counted against the reader's maxImages
            if (image != null)
                image.close();
            image = next;
            dropMismatchedPair();
            createTask();
            this.notifyAll();
            Log.d(TAG, "Add new img to queue");
        }
    }

    protected  abstract void createTask();

    @Override
    public void setCaptureResult(CaptureResult  captureResult)
    {
        synchronized (this)
        {
            Log.d(TAG,"setCaptureResult");
            result = captureResult;
            dropMismatchedPair();
            createTask();
            this.notifyAll();
        }
    }

    @Override
    public boolean setToPreview() {
        return setToPreview;
    }

    @Override
    public void release()
    {
        synchronized (this)
        {
            released = true;
            this.notifyAll();
        }
        Log.d(TAG,"release");
        if (imageReader != null)
            imageReader.close();
        if (image != null)
            image.close();
        SharedBackgroundHandlerPool.getInstance().releaseHandler("AbstractImageCapture");

    }


}
