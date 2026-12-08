package glasscam.cam.ui.themenextgen.adapter;

import android.os.Parcelable;

import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;
import androidx.fragment.app.FragmentStatePagerAdapter;


import glasscam.GlassCamApplication;
import glasscam.cam.ui.EmptyFragment;
import glasscam.cam.ui.themenextgen.fragment.NextGenCameraSettingFragment;
import glasscam.cam.ui.themenextgen.fragment.NextGenCameraUiFragment;
import glasscam.settings.SettingKeys;
import glasscam.settings.SettingsManager;
import glasscam.viewer.screenslide.views.ScreenSlideFragment;

public class NextGenCameraUiSlidePagerAdapter extends FragmentStatePagerAdapter
{
    private final NextGenCameraSettingFragment settingsMenuFragment = new NextGenCameraSettingFragment();
    private final ScreenSlideFragment screenSlideFragment = new ScreenSlideFragment();
    private final NextGenCameraUiFragment cameraUiFragment = new NextGenCameraUiFragment();
    private final EmptyFragment emptyFragment = new EmptyFragment();

    ScreenSlideFragment.ButtonClick click;
    SettingsManager settingsManager;
    /** I5: built over the lock screen - the camera page is the only page. */
    private final boolean cameraOnly;

    public NextGenCameraUiSlidePagerAdapter(FragmentManager fm, ScreenSlideFragment.ButtonClick click, boolean cameraOnly) {
        super(fm);
        this.click = click;
        this.cameraOnly = cameraOnly;
        settingsManager = GlassCamApplication.settingsManager();
    }

    /** The camera page's position: 1 normally, 0 when it is the only page. */
    public int cameraPage() {
        return cameraOnly ? 0 : 1;
    }

    public boolean isCameraOnly() {
        return cameraOnly;
    }

    @Override
    public Fragment getItem(int position) {
        if (cameraOnly)
            position = 1;
        if (position == 0) {
            return settingsMenuFragment;
        }
        else if (position == 2) {
            if (screenSlideFragment != null) {
                screenSlideFragment.setOnBackClickListner(click);
            }
            return screenSlideFragment;
        }
        else {
            if (settingsManager.get(SettingKeys.HIDE_CAMERA_UI).get())
                return emptyFragment;
            return cameraUiFragment;
        }
    }

    @Override
    public int getCount() {
        return cameraOnly ? 1 : 3;
    }

    @Nullable
    @Override
    public Parcelable saveState() {
        return null;
    }
}