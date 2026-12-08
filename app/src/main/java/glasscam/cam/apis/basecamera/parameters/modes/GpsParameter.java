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

package glasscam.cam.apis.basecamera.parameters.modes;

import com.hazia.glasscam.R;

import glasscam.ActivityAbstract;
import glasscam.GlassCamApplication;
import glasscam.cam.ActivityGlassCamMain;
import glasscam.cam.apis.basecamera.CameraWrapperInterface;
import glasscam.cam.apis.basecamera.parameters.AbstractParameter;
import glasscam.settings.SettingKeys;
import glasscam.settings.mode.BooleanSettingModeInterface;
import glasscam.utils.LocationManager;
import glasscam.utils.PermissionManager;

/**
 * Created by troop on 21.07.2015.
 * if you get fine loaction error ignore it, permission are set in app project where everything
 * gets builded
 */
public class GpsParameter extends AbstractParameter implements BooleanSettingModeInterface
{
    private final CameraWrapperInterface cameraUiWrapper;

    private boolean userAcceptedPermission = false;
    private boolean askedForPermission = false;
    private final PermissionManager permissionManager;
    private final LocationManager locationManager;

    public GpsParameter(CameraWrapperInterface cameraUiWrapper)
    {
        super(SettingKeys.LOCATION_MODE);
        permissionManager = ActivityAbstract.permissionManager();
        locationManager = ActivityGlassCamMain.locationManager();
        this.cameraUiWrapper = cameraUiWrapper;
        userAcceptedPermission = permissionManager.isPermissionGranted(PermissionManager.Permissions.Location);
    }

    @Override
    public ViewState getViewState() {
        return ViewState.Visible;
    }

    /** The stored setting alone decides (SPEC C21): until 4.3.105 any parameter built with a camera
     *  answered "On", so Camera2 photos kept their geotag after the user turned location off. */
    @Override
    public String getStringValue()
    {
        return GlassCamApplication.getStringFromRessources(
                settingsManager.getGlobal(SettingKeys.LOCATION_MODE).get() ? R.string.on_ : R.string.off_);
    }

    @Override
    public String[] getStringValues() {
        return new String[] { GlassCamApplication.getStringFromRessources(R.string.off_), GlassCamApplication.getStringFromRessources(R.string.on_) };
    }

    @Override
    public void setStringValue(String valueToSet, boolean setToCamera)
    {
        set(valueToSet.equals(GlassCamApplication.getStringFromRessources(R.string.on_)));
    }

    @Override
    public boolean get() {
        return settingsManager.getGlobal(SettingKeys.LOCATION_MODE).get();
    }

    @Override
    public void set(boolean bool) {
        if (bool && permissionManager.isPermissionGranted(PermissionManager.Permissions.Location))
        {
            settingsManager.getGlobal(SettingKeys.LOCATION_MODE).set(true);
            locationManager.startListing();
            fireStringValueChanged(GlassCamApplication.getStringFromRessources(R.string.on_));
        }
        else
        {
            if (!userAcceptedPermission && !askedForPermission)
                if (bool
                        && !permissionManager.isPermissionGranted(PermissionManager.Permissions.Location))
                    permissionManager.requestPermission(PermissionManager.Permissions.Location);
            settingsManager.getGlobal(SettingKeys.LOCATION_MODE).set(false);
            // Off stops the listener and drops the last fix, so no capture can still read one (C21).
            locationManager.stopLocationListining();
            fireStringValueChanged(GlassCamApplication.getStringFromRessources(R.string.off_));
            askedForPermission = false;
        }
    }
}
