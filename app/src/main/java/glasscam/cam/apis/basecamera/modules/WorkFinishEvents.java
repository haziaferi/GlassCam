package glasscam.cam.apis.basecamera.modules;

import glasscam.file.holder.BaseHolder;

/**
 * Created by troop on 12.06.2017.
 */

public interface WorkFinishEvents {
    /**
     * Notifys the ui that a new file is saved
     * @param file that is new
     */
    void fireOnWorkFinish(BaseHolder file);

    /**
     * Notifys the ui that a new files are saved
     * @param files that are new
     */
    void fireOnWorkFinish(BaseHolder[] files);

    void internalFireOnWorkDone(BaseHolder file);

    /**
     * F2: a save ended without a file (refused, failed, or its half-written entry deleted). It is not
     * reported as a capture; modules that wait for saves (a burst, the interval loop) still move on.
     */
    default void internalFireOnWorkFailed() { }

}
