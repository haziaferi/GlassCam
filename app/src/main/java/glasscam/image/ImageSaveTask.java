package glasscam.image;

import android.location.Location;
import android.media.Image;
import android.os.Build;
import android.os.ParcelFileDescriptor;

import androidx.annotation.RequiresApi;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;

import glasscam.GlassCamApplication;
import glasscam.cam.apis.basecamera.modules.ModuleInterface;
import glasscam.dng.DngProfile;
import glasscam.file.FileListController;
import glasscam.file.holder.BaseHolder;
import glasscam.file.holder.FileHolder;
import glasscam.file.holder.UriHolder;
import glasscam.jni.ExifInfo;
import glasscam.jni.GpsInfo;
import glasscam.jni.OpCode;
import glasscam.jni.RawToDng;
import glasscam.settings.SettingsManager;
import glasscam.utils.Log;

/**
 * Created by KillerInk on 13.11.2017.
 */

public class ImageSaveTask extends ImageTask
{
    private final String TAG = ImageSaveTask.class.getSimpleName();

    public final static int JPEG = 0;
    public final static int RAW10 = 1;
    public final static int RAW12 = 2;
    public final static int RAW_SENSOR = 3;
    public final static int DUMP_RAWDATA = 4;


    private byte[] bytesTosave;
    private int imageFormat = JPEG;
    private DngProfile profile;
    private File filename;
    private boolean externalSD;
    private int orientation = 0;
    private Location location;
    private boolean forceRawToDng = false;

    private float fnum, focal = 0;
    private int mISO;
    private float exposureTime;
    private int flash = 0;
    private float expoindex;
    private String whitebalance;
    private final ModuleInterface moduleInterface;

    private OpCode opcode;
    private float baselineExposure = 0;
    private final float baselineExposureOffset = 0;
    private int greensplit = 0;
    private final SettingsManager settingsManager;
    private final FileListController fileListController;
    private Image image;
    private int crop_width, crop_height;


    public ImageSaveTask(ModuleInterface moduleInterface)
    {
        this.moduleInterface = moduleInterface;
        settingsManager = GlassCamApplication.settingsManager();
        fileListController = GlassCamApplication.fileListController();
    }


    public void clear()
    {
        this.whitebalance = null;
        this.location =null;
        this.filename = null;
        this.profile = null;
        this.bytesTosave = null;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) {
            if (image != null)
            {
                image.close();
            }
        }
    }

    public void setBytesTosave(byte[] bytes, int imageFormat)
    {
        this.bytesTosave = bytes;
        this.imageFormat = imageFormat;
    }

    public void setByteBufferTosave(Image buffer, int imageFormat)
    {
        this.image = buffer;
        this.imageFormat = imageFormat;
    }

    public void setDngProfile(DngProfile profile)
    {
        this.profile = profile;
    }

    public void setFilePath(File file, boolean externalSD)
    {
        this.filename = file;
        this.externalSD =externalSD;
    }

    public void setOrientation(int orientation)
    {
        this.orientation = orientation;
    }

    public void setLocation(Location location)
    {
        this.location = location;
    }

    public void setForceRawToDng(boolean forceRawToDng)
    {
        this.forceRawToDng =forceRawToDng;
    }

    public void setFnum(float fnum)
    {
        this.fnum = fnum;
    }

    public void setFocal(float focal)
    {
        this.focal = focal;
    }

    public void setIso(int iso)
    {
        this.mISO = iso;
    }

    public void setExposureTime(float exposureTime)
    {
        this.exposureTime = exposureTime;
    }

    public void setFlash(int flash)
    {
        this.flash = flash;
    }

    public void setExposureIndex(float expoindex)
    {
        this.expoindex = expoindex;
    }

    public void setWhiteBalance(String wb)
    {
        this.whitebalance = wb;
    }

    public void setOpCode(OpCode opCode){
        this.opcode = opCode;
    }

    public void setBaselineExposure(float baselineExposure)
    {
        this.baselineExposure = baselineExposure;
    }

    public void setBayerGreenSplit(int greenSplit)
    {
        this.greensplit = greenSplit;
    }

    public void setCrop_WidthHeight(int width,int height)
    {
        this.crop_width = width;
        this.crop_height = height;
    }

    @Override
    public boolean process()
    {
        if(imageFormat == RAW10 || (imageFormat == RAW_SENSOR && forceRawToDng)){
            Log.d(TAG, "saveRawToDng");
            saveRawToDng();
            clear();
            return true;
        }
        else if (imageFormat == JPEG) {
            Log.d(TAG, "saveJpeg");
            saveJpeg();
            clear();
            return true;
        }
        else if (imageFormat == DUMP_RAWDATA){
            saveJpeg();
            clear();
        }
        Log.d(TAG,"Save done");
        return false;
    }

    @RequiresApi(api = Build.VERSION_CODES.KITKAT)
    private void saveRawToDng()
    {
        RawToDng rawToDng = RawToDng.GetInstance();
        ParcelFileDescriptor pfd = null;
        if (location != null)
        {
            GpsInfo gpsInfo = new GpsInfo(location);
            rawToDng.SetGpsData(gpsInfo.getByteBuffer());
        }
        ExifInfo info = new ExifInfo(mISO,flash,exposureTime,focal,fnum,expoindex,"",orientation+"");
        rawToDng.setExifData(info);
//        if (whitebalance != null)
//            rawToDng.SetWBCT(whitebalance);
        if (settingsManager.getOpCode() != null)
            rawToDng.setOpCode(settingsManager.getOpCode());
        else if (opcode != null)
            rawToDng.setOpCode(opcode);

        rawToDng.setBaselineExposure(baselineExposure);
        rawToDng.setBaselineExposureOffset(baselineExposureOffset);
        rawToDng.setBayerGreenSplit(greensplit);
        rawToDng.setCropWidthHeight(crop_width,crop_height);
        BaseHolder fileholder = null;
        boolean written = false;
        try {
            // null when refused (the GlassCam/ folder is unavailable, the user was told): reported as failed below
            fileholder = fileListController.getNewImgFileHolder(filename);
            // F2: the writer runs only on a file that opened, and its result decides what is reported;
            // until 4.3.106 a failed open still ran the writer and every save was reported as a capture
            if (fileholder instanceof FileHolder) {
                rawToDng.setBayerData(bytesTosave, filename.getAbsolutePath());
                written = rawToDng.WriteDngWithProfile(profile);
            }
            else if(fileholder instanceof UriHolder) {
                pfd = ((UriHolder)fileholder).getParcelFileDescriptor();
                if (bytesTosave != null)
                    rawToDng.SetBayerDataFD(bytesTosave, pfd, filename.getName());
                else
                    rawToDng.SetBayerDataBufFD(image.getPlanes()[0].getBuffer(), pfd, filename.getName());
                written = rawToDng.WriteDngWithProfile(profile);
            }
        } catch (FileNotFoundException | RuntimeException e) {
            Log.WriteEx(e);
        } finally {
            if (image != null)
                image.close();   // after the write: SetBayerDataBufFD reads the plane in place
        }
        reportSave(fileholder, written);
    }

    private void saveJpeg()
    {
        Log.d(TAG, "Start Saving Bytes");
        BaseHolder fileholder = fileListController.getNewImgFileHolder(filename);
        if (fileholder == null) {   // refused: the GlassCam/ folder is unavailable (the user was told)
            moduleInterface.internalFireOnWorkFailed();
            return;
        }
        boolean written = false;
        try {
            try (BufferedOutputStream outStream = new BufferedOutputStream(fileholder.getOutputStream())) {
                outStream.write(bytesTosave);
                outStream.flush();
            }
            written = true;   // after the close: a failing close (the last bytes to disk) is a failed save
        } catch (IOException | RuntimeException e) {
            Log.WriteEx(e);
        }
        reportSave(fileholder, written);
        Log.d(TAG, "End Saving Bytes");
    }

    /** F2: a written file is reported as the capture; a failed one is deleted and reported as failed. */
    private void reportSave(BaseHolder fileholder, boolean written)
    {
        if (written) {
            moduleInterface.internalFireOnWorkDone(fileholder);
            return;
        }
        deleteFailedSave(fileholder);
        moduleInterface.internalFireOnWorkFailed();
    }



}
