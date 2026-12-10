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

package glasscam.cam.ui.handler;


import android.content.res.Configuration;
import android.graphics.Point;
import android.graphics.Rect;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.Animation;
import android.view.animation.AnimationUtils;
import android.widget.ImageView;
import android.widget.RelativeLayout.LayoutParams;

import com.hazia.glasscam.R;

import glasscam.ActivityAbstract;
import glasscam.GlassCamApplication;
import glasscam.cam.ActivityGlassCamMain;
import glasscam.cam.apis.basecamera.CameraWrapperInterface;
import glasscam.cam.apis.basecamera.parameters.AbstractParameter;
import glasscam.cam.apis.basecamera.parameters.ParameterInterface;
import glasscam.cam.apis.camera1.Camera1;
import glasscam.cam.apis.camera2.Camera2;
import glasscam.cam.previewpostprocessing.PreviewController;
import glasscam.cam.ui.handler.ImageViewTouchAreaHandler.I_TouchListnerEvent;
import glasscam.settings.SettingKeys;
import glasscam.settings.SettingsManager;
import glasscam.utils.DisplayUtil;
import glasscam.utils.Log;
import glasscam.views.FocusSelector;
import glasscam.views.pagingview.PagingViewTouchState;


/**
 * Created by troop on 02.09.2014.
 */
public class FocusImageHandler extends AbstractFocusImageHandler
{
    private static final String TAG =  FocusImageHandler.class.getSimpleName();
    private CameraWrapperInterface wrapper;
    private final FocusSelector focusImageView;
    private int disHeight;
    private int disWidth;
    private final int recthalf;
    private final ImageView meteringArea;
    private boolean touchToFocusIsSupported = false;
    private boolean meteringIsSupported = false;
    private boolean waitForFocusEnd = false;

    private final SettingsManager settingsManager;
    private final PreviewController previewController;
    private PagingViewTouchState pagingViewTouchState;

    public FocusImageHandler(View view, ActivityAbstract fragment, PagingViewTouchState pagingViewTouchState)
    {
        super(fragment);
        settingsManager = GlassCamApplication.settingsManager();
        previewController = ActivityGlassCamMain.previewController();
        focusImageView = view.findViewById(R.id.imageView_Crosshair);
        this.pagingViewTouchState = pagingViewTouchState;
        meteringArea = view.findViewById(R.id.imageView_meteringarea);
        recthalf = fragment.getResources().getDimensionPixelSize(R.dimen.cameraui_focusselector_width)/2;

        meteringArea.setVisibility(View.GONE);
        if (wrapper != null)
            meteringArea.setOnTouchListener(new ImageViewTouchAreaHandler(meteringArea, wrapper, meteringTouch,previewController));
    }

    public void SetCamerUIWrapper(CameraWrapperInterface cameraUiWrapper)
    {
        wrapper = cameraUiWrapper;
        if(cameraUiWrapper instanceof Camera1 || cameraUiWrapper instanceof Camera2) {
            centerImageView(meteringArea);
            meteringArea.setOnTouchListener(new ImageViewTouchAreaHandler(meteringArea, wrapper, meteringTouch,previewController));
            if (wrapper.isAeMeteringSupported())
            {
                meteringArea.setVisibility(View.VISIBLE);
                meteringIsSupported = true;
            }
            else {
                meteringArea.setVisibility(View.GONE);
                meteringIsSupported = false;

            }

        }
        else
        {
            meteringArea.setVisibility(View.GONE);
            meteringIsSupported = false;
        }
        if (wrapper.getFocusHandler() != null) {
            wrapper.getFocusHandler().focusEvent = this;
            TouchToFocusSupported(wrapper.getFocusHandler().isTouchSupported());
        }
        focusImageView.setVisibility(View.GONE);
    }

    @Override
    public void FocusStarted(int x, int y)
    {
        waitForFocusEnd = true;

        Log.d(TAG,"FocusStarted");
        disWidth = previewController.getViewWidth();
        disHeight = previewController.getViewHeight();

        /*if (rect == null)
        {
            int halfwidth = disWidth / 2;
            int halfheight = disHeight / 2;
            rect = new FocusRect(halfwidth - recthalf, halfheight - recthalf, halfwidth + recthalf, halfheight + recthalf,halfwidth,halfheight);
        }*/
        final LayoutParams mParams = (LayoutParams) focusImageView.getLayoutParams();
        mParams.leftMargin = x + previewController.getMargineLeft();
        mParams.topMargin = y+ previewController.getMargineTop();

        focusImageView.post(() -> {
            focusImageView.setLayoutParams(mParams);
            //focusImageView.setBackgroundResource(R.drawable.crosshair_circle_normal);
            focusImageView.setFocusCheck(false);
            focusImageView.setVisibility(View.VISIBLE);
            Animation anim = AnimationUtils.loadAnimation(focusImageView.getContext(), R.anim.scale_focusimage);
            focusImageView.startAnimation(anim);
        });

    }

    @Override
    public void FocusFinished(final boolean success,float near,float far,float opti)
    {
        if (waitForFocusEnd) {
            waitForFocusEnd = false;
                focusImageView.post(() -> {
                    focusImageView.setFocusCheck(success);
                    focusImageView.setFocusDistances(near,far,opti);
                    Log.d(TAG,"Focus success:" + success + " TouchtoCapture:" + settingsManager.getGlobal(SettingKeys.TOUCH_TO_CAPTURE).get());
                    if (success && settingsManager.getGlobal(SettingKeys.TOUCH_TO_CAPTURE).get() && !wrapper.getModuleHandler().getCurrentModule().ModuleName().equals(GlassCamApplication.getStringFromRessources(R.string.module_video))) {
                        Log.d(TAG,"start capture");
                        wrapper.getModuleHandler().startWork();
                    }


                    focusImageView.setAnimation(null);
                });
            }

    }


    @Override
    public void TouchToFocusSupported(boolean isSupported)
    {
        touchToFocusIsSupported = isSupported;
        if (!isSupported)
            focusImageView.post(()->focusImageView.setVisibility(View.GONE));
    }

    @Override
    public void AEMeteringSupported(final boolean isSupported)
    {
        meteringIsSupported = isSupported;
        meteringArea.post(() -> {
            if (isSupported)
                meteringArea.setVisibility(View.VISIBLE);
            else
                meteringArea.setVisibility(View.GONE);
        });

    }

    @Override
    public boolean onTouchEvent(MotionEvent event)
    {
        /*if (wrapper instanceof SonyCameraRemoteFragment)
            wrapper.getFocusHandler().SetMotionEvent(event);*/
        return false;
    }

    private final I_TouchListnerEvent meteringTouch = new I_TouchListnerEvent() {
        @Override
        public void onAreaCHanged(int x, int y, int previewWidth, int previewHeight) {
            // C26: placed like a tap, then handed on in pixels of the drawn preview (until 4.3.108
            // both APIs took the raw view pixels for 0..1 fractions)
            float[] pos = toPreview(x, y);
            if (wrapper != null && pos != null && wrapper.getFocusHandler() != null) {
                int dw = previewController.getDrawnWidth();
                int dh = previewController.getDrawnHeight();
                wrapper.getFocusHandler().SetMeteringAreas((int) (pos[0] * dw), (int) (pos[1] * dh), dw, dh);
            }
        }

        @Override
        public void OnAreaClick(int x, int y) {
            OnClick(x,y);
        }

        @Override
        public void OnAreaLongClick(int x, int y) {
            
        }

        /**
         * Disable the viewpager touch while moving to avoid that settings or screenslide get open
         * @param moving when true disable viewpager from CameraUI
         *               else allow swiping
         */
        @Override
        public void IsMoving(boolean moving)
        {
            //disable exposure lock that metering can get applied
            ParameterInterface expolock = wrapper.getParameterHandler().get(SettingKeys.EXPOSURE_LOCK);
            if (moving && expolock != null && expolock.getViewState() == AbstractParameter.ViewState.Visible && expolock.getStringValue().equals("true"))
            {
                expolock.setStringValue("false",true);
            }
            //enable/disable viewpager touch
            pagingViewTouchState.setTouchEnable(!moving);
        }
    };

    /*
    This listen to clicks that happen inside awb or exposuremetering
    and translate that postion into preview coordinates for touchtofocus
     */
    public void OnClick(int x, int y)
    {
        if (!touchToFocusIsSupported) {
            focusImageView.setVisibility(View.GONE);
            return;
        }
        Log.d(TAG, "touch x y " + x + "/" + y);
        float[] pos = toPreview(x, y);
        if (pos == null)
            return;
        Log.d(TAG, "normalized pos  x/y " + pos[0] + "/" + pos[1]);
        x -= (recthalf +previewController.getMargineLeft());
        y -= (recthalf +previewController.getMargineTop());
        if (wrapper.getFocusHandler() != null)
            wrapper.getFocusHandler().StartTouchToFocus(x,y,previewController.getViewWidth(),previewController.getViewHeight(), pos[0], pos[1]);
    }

    /**
     * C26: a view point as 0..1 across the frame as drawn, or null outside it; the preview says
     * where it drew the frame (NormalPreview fits it in the view, GLPreview.scale lays its view out).
     * Until 4.3.108 the tap was divided by the view's size after taking off a margin computed from
     * the stream's size, so a centre tap focused about 31 % across.
     */
    private float[] toPreview(int x, int y)
    {
        float left = previewController.getDrawnLeft();
        float top = previewController.getDrawnTop();
        float dw = previewController.getDrawnWidth();
        float dh = previewController.getDrawnHeight();
        if (dw <= 0 || dh <= 0)
            return null;
        float nx = (x - left) / dw;
        float ny = (y - top) / dh;
        if (nx < 0 || nx > 1 || ny < 0 || ny > 1)
            return null;
        return new float[] { nx, ny };
    }


    /*
    Centers the attached Imageview
     */
    private Rect centerImageView(ImageView imageview)
    {
        int width = 0;
        int height = 0;

        if(fragment == null)
            return null;
        Point displaySize = DisplayUtil.getDisplaySize();
        if (fragment.getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE) {
            width = displaySize.x;
            height = displaySize.y;
        }
        else
        {
            height = displaySize.x;
            width = displaySize.y;
        }
        imageview.setX(width/2 - recthalf);
        imageview.setY(height/2 - recthalf);

        return new Rect((int)imageview.getX() - recthalf, (int)imageview.getX() + recthalf, (int)imageview.getY() - recthalf, (int)imageview.getY() + recthalf);
    }
}
