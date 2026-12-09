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

package glasscam.cam.apis.camera1.modules;

import android.hardware.Camera;
import android.os.Handler;

import com.hazia.glasscam.R;

import java.io.File;
import java.util.Date;

import glasscam.GlassCamApplication;
import glasscam.cam.apis.basecamera.parameters.AbstractParameter;
import glasscam.cam.apis.basecamera.parameters.ParameterInterface;
import glasscam.cam.apis.camera1.Camera1;
import glasscam.cam.event.capture.CaptureStates;
import glasscam.file.holder.BaseHolder;
import glasscam.settings.Frameworks;
import glasscam.settings.SettingKeys;
import glasscam.utils.Log;


/**
 * Created by troop on 16.08.2014.
 */
public class BracketModule extends PictureModule {

    private final String TAG = BracketModule.class.getSimpleName();

    private int hdrCount;
    private BaseHolder[] files;

    public BracketModule(Camera1 cameraUiWrapper, Handler mBackgroundHandler, Handler mainHandler) {
        super(cameraUiWrapper, mBackgroundHandler, mainHandler);
        name = GlassCamApplication.getStringFromRessources(R.string.module_hdr);
    }

    //ModuleInterface START
    @Override
    public String ModuleName() {
        return name;
    }

    @Override
    public void DoWork() {
        mBackgroundHandler.post(() -> {
            // C24: a press during a bracket used to restart it mid-way; now that a refused picture ends
            // the bracket, it would also end the one in flight
            if (waitForPicture) {
                Log.d(TAG, "bracket in flight, skip it");
                return;
            }
            if (settingsManager.getGlobal(SettingKeys.LOCATION_MODE).get())
                cameraHolder.SetLocation(locationManager.getCurrentLocation());
            files = new BaseHolder[3];
            hdrCount = 0;
            String picformat = cameraUiWrapper.getParameterHandler().get(SettingKeys.PICTURE_FORMAT).getStringValue();
            if (picformat.equals(GlassCamApplication.getStringFromRessources(R.string.dng_)) || picformat.equals(GlassCamApplication.getStringFromRessources(R.string.bayer_))) {
                ParameterInterface zsl = cameraUiWrapper.getParameterHandler().get(SettingKeys.ZSL);
                if (zsl != null && zsl.getViewState() == AbstractParameter.ViewState.Visible
                        && zsl.getStringValue().equals("on")
                        && (settingsManager.getFrameWork() != Frameworks.MTK))
                    zsl.setStringValue("off", true);
            }
            changeCaptureState(CaptureStates.image_capture_start);
            waitForPicture = true;

            setExposureToCamera();
            sleep(400);
            startcapturetime = new Date().getTime();
            if (!cameraHolder.TakePicture(BracketModule.this)) captureRefused();

        });
    }

    /** C24: a refused or empty frame ends the bracket and puts the exposure back to 0 EV. */
    @Override
    protected void captureRefused() {
        super.captureRefused();
        hdrCount = 3;   // past the bracket: setExposureToCamera sets 0 EV, as after a full one
        setExposureToCamera();
    }

    @Override
    public String ShortName() {
        return "Bracket";
    }

    @Override
    public String LongName() {
        return "Bracketing";
    }

    @Override
    public boolean IsWorking() {
        return isWorking;
    }

    @Override
    public boolean isCaptureRunning() {
        return waitForPicture;
    }

    //ModuleInterface END

    private void setExposureToCamera() {
        int value = 0;
        if (hdrCount == 0) {
            value = -2;
        } else if (hdrCount == 1)
            value = 0;
        else if (hdrCount == 2)
            value = 2;

        Log.d(TAG, "Set HDR Exposure to :" + value + "for image count " + hdrCount);
        int toset = value + cameraUiWrapper.getParameterHandler().get(SettingKeys.M_EXPOSURE_COMPENSATION).getStringValues().length / 2;
        cameraUiWrapper.getParameterHandler().get(SettingKeys.M_EXPOSURE_COMPENSATION).setIntValue(toset, true);
        Log.d(TAG, "HDR Exposure SET");
    }

    @Override
    public void onPictureTaken(byte[] data, Camera camera) {
        if (settingsManager.getGlobal(SettingKeys.PLAY_SHUTTER_SOUND).get())
            soundPlayer.play();
        if (data == null) {
            // C24: until 4.3.107 the bracket waited for this frame forever, holding BACK
            Log.d(TAG, "onPictureTaken: no data, bracket ended");
            startPreview();
            captureRefused();
            return;
        }
        if (!waitForPicture) {
            isWorking = false;
            return;
        }
        hdrCount++;
        String picFormat = cameraUiWrapper.getParameterHandler().get(SettingKeys.PICTURE_FORMAT).getStringValue();
        saveImage(data, picFormat);
        startPreview();
        if (hdrCount == 3)//handel normal capture
        {
            waitForPicture = false;
            isWorking = false;
            changeCaptureState(CaptureStates.image_capture_stop);
            setExposureToCamera();
            fireOnWorkFinish(files);
        } else {
            setExposureToCamera();
            sleep(600);
            startcapturetime = new Date().getTime();
            if (!cameraHolder.TakePicture(BracketModule.this)) captureRefused();
        }
        data = null;
    }

    @Override
    protected File getFile(String fileending) {
        return new File(fileListController.getNewFilePathBurst(settingsManager.GetWriteExternal(), fileending, hdrCount));
    }

    private void sleep(int time) {
        try {
            Thread.sleep(time);
        } catch (InterruptedException ex) {
            Log.WriteEx(ex);
        }
    }

    @Override
    public void internalFireOnWorkDone(BaseHolder file) {
        files[hdrCount - 1] = file;
    }

}
