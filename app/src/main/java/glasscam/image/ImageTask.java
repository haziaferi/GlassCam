package glasscam.image;

import glasscam.GlassCamApplication;
import glasscam.file.holder.BaseHolder;
import glasscam.utils.Log;

/**
 * Created by KillerInk on 13.11.2017.
 */

public abstract class ImageTask implements Runnable {
    public abstract boolean process();
    private Thread currentThread;
    public Thread getThread()
    {
        return currentThread;
    }

    @Override
    public void run() {
        currentThread = Thread.currentThread();
        if (Thread.interrupted()) {
            return;
        }
        process();
    }

    /**
     * F2: a save that failed leaves an empty or truncated entry behind (the holder is created before
     * the write). Remove it instead of reporting it as a capture, and tell the user (a refused
     * capture, with no holder, was already told why); a failing delete must not throw.
     */
    protected static void deleteFailedSave(BaseHolder fileholder) {
        if (fileholder == null)
            return;
        try {
            fileholder.delete(GlassCamApplication.getContext());
        } catch (RuntimeException ex) {
            Log.WriteEx(ex);
        }
        GlassCamApplication.fileListController().reportFailedSave(fileholder.getName());
    }
}
