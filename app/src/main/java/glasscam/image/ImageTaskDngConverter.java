package glasscam.image;

import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CaptureResult;
import android.hardware.camera2.DngCreator;
import android.location.Location;
import android.media.Image;
import android.os.Build;

import androidx.annotation.RequiresApi;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;

import glasscam.ActivityInterface;
import glasscam.GlassCamApplication;
import glasscam.cam.apis.basecamera.modules.ModuleInterface;
import glasscam.file.FileListController;
import glasscam.file.holder.BaseHolder;
import glasscam.utils.Log;


public class ImageTaskDngConverter extends ImageTask {

    private CaptureResult captureResult;
    private Image image;
    private CameraCharacteristics characteristics;
    private File file;
    private ActivityInterface activityInterface;
    private int orientation;
    private Location location;
    private final ModuleInterface moduleInterface;
    private final FileListController fileListController;

    private final String TAG = ImageTaskDngConverter.class.getSimpleName();

    public ImageTaskDngConverter(CaptureResult captureResult, Image image, CameraCharacteristics characteristics, File file, int orientation, Location location, ModuleInterface moduleInterface)
    {
        this.captureResult = captureResult;
        this.image = image;
        this.characteristics =characteristics;
        this. file = file;
        this.activityInterface = activityInterface;
        this.orientation = orientation;
        this.location = location;
        this.moduleInterface = moduleInterface;
        fileListController = GlassCamApplication.fileListController();
    }

    @RequiresApi(api = Build.VERSION_CODES.LOLLIPOP)
    @Override
    public boolean process() {
        Log.d(TAG, "Create DNG");

        // D8: DngCreator's constructor and writeImage throw unchecked exceptions (IllegalArgumentException
        // for a result without the needed tags, IllegalStateException for a closed or mismatched image).
        // Uncaught here they killed the save thread and leaked the Image, which starves the ImageReader.
        // Every path now closes the image, the creator and the stream, and a failed write deletes its
        // half-written file instead of reporting it as a capture.
        DngCreator dngCreator = null;
        BaseHolder fileholder = null;
        boolean written = false;
        try
        {
            dngCreator = new DngCreator(characteristics, captureResult);
            //Orientation 90 is not a valid EXIF orientation value, android doc says that is valid!
            //The clockwise rotation angle in degrees, relative to the orientation to the camera, that the JPEG picture needs to be rotated by, to be viewed upright.
            try {
                dngCreator.setOrientation(orientation);
            }
            catch (IllegalArgumentException ex)
            {
                Log.WriteEx(ex);
            }
            if (location != null)
                dngCreator.setLocation(location);

            fileholder = fileListController.getNewImgFileHolder(file);
            if (fileholder == null)   // refused: the GlassCam/ folder is unavailable (the user was told)
                throw new IOException("no file for " + file.getName());
            try (OutputStream out = fileholder.getOutputStream()) {
                if (out == null)
                    throw new IOException("no output stream for " + fileholder.getName());
                dngCreator.writeImage(out, image);
            }
            written = true;
        } catch (IOException | RuntimeException ex) {
            Log.WriteEx(ex);
        }
        finally {
            if (dngCreator != null)
                dngCreator.close();
            if (image != null)
                image.close();
            if (!written)
                deleteFailedSave(fileholder);

            this.captureResult = null;
            this.image = null;
            this.characteristics =null;
            this. file = null;
            this.activityInterface = null;
            this.orientation = 0;
            this.location = null;
        }
        if (written)
            moduleInterface.internalFireOnWorkDone(fileholder);
        else
            moduleInterface.internalFireOnWorkFailed();   // a burst or the interval loop still moves on
        return false;
    }
}
