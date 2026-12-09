package glasscam.cam.apis.camera2.modules.helper;

public interface RdyToSaveImg
{
    void onRdyToSaveImg();

    /**
     * The camera failed the frame: no image will be saved for it (C24).
     * @param flushed dropped by abortCaptures or a session close, whose caller ends the capture itself
     */
    void onCaptureFailed(boolean flushed);
}