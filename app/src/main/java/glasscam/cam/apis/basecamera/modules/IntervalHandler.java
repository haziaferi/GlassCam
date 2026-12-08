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

package glasscam.cam.apis.basecamera.modules;

import android.os.Handler;
import android.os.SystemClock;

import glasscam.GlassCamApplication;
import glasscam.utils.SharedBackgroundHandlerPool;
import glasscam.cam.ActivityGlassCamMain;
import glasscam.cam.ui.handler.UserMessageHandler;
import glasscam.settings.SettingKeys;
import glasscam.settings.SettingsManager;
import glasscam.utils.Log;

/**
 * Created by Ingo on 04.10.2015.
 */
public class IntervalHandler
{
    private final SuperDoWork picmodule;

    private final String TAG = IntervalHandler.class.getSimpleName();

    //the sleeptime how long the cam waits for the next capture in ms
    private int sleepTimeBetweenCaptures;
    //how long the interval should run, 0 = infinity, maybe its need a check if sd is full^^
    private int fullIntervalCaptureDuration;
    private long startTime;
    // working, run and captureDone are guarded by waitForCaptureEnd; working is volatile for IsWorking()
    private volatile boolean working;
    private int run;
    private boolean captureDone;
    /** Longest wait for one capture to be saved: room for a long manual exposure plus a DNG write. */
    private static final long CAPTURE_WAIT_MS = 120_000;
    //holds the time that is gone bevor next capture happens in Sec
    private int timeGoneTillNextCapture;

    private Handler intervalBackgroundHandler;

    private final Object waitForCaptureEnd = new Object();
    private final SettingsManager settingsManager;
    private final UserMessageHandler userMessageHandler;

    public interface SuperDoWork
    {
        void SuperDoTheWork();
        boolean isWorking();
        void IntervalCaptureIsDone();
    }


    public boolean IsWorking() {return working;}

    public IntervalHandler(SuperDoWork picmodule)
    {
        this.picmodule = picmodule;
        settingsManager = GlassCamApplication.settingsManager();
        userMessageHandler = ActivityGlassCamMain.userMessageHandler();
    }

    public void Init()
    {

    }

    public void Destroy()
    {
        if (working)
            CancelInterval();
        // picmodule stays: the module keeps this handler across DestroyModule/InitModule, and until
        // 4.3.106 the next run after a module switch dereferenced the null it left here
    }

    public void notifyImageCaptured()
    {
        synchronized (waitForCaptureEnd) {
            captureDone = true;   // kept until the loop reads it, so a notify before the wait is not lost
            waitForCaptureEnd.notifyAll();
        }
    }

    public void StartInterval()
    {
        synchronized (waitForCaptureEnd) {
            if (working)
                return;
            working = true;
        }
        Log.d(TAG, "Start Interval" + " " + Thread.currentThread().getName());

        startTime = SystemClock.uptimeMillis();
        String sleep = settingsManager.get(SettingKeys.INTERVAL_SHUTTER_SLEEP).get();
        if (sleep.contains(" sec"))
            sleepTimeBetweenCaptures = Integer.parseInt(sleep.replace(" sec",""))*1000;
        if (sleep.contains(" min"))
            sleepTimeBetweenCaptures = Integer.parseInt(sleep.replace(" min",""))*60*1000;

        String duration = settingsManager.get(SettingKeys.INTERVAL_DURATION).get();
        if (duration.equals("∞"))
            fullIntervalCaptureDuration = 0;
        else if (duration.contains(" min"))
            fullIntervalCaptureDuration = Integer.parseInt(duration.replace(" min",""));
        else if (duration.contains(" h"))
            fullIntervalCaptureDuration = Integer.parseInt(duration.replace(" h",""))*60;

        //startShutterDelay();
        startInterval();
    }




    private void startInterval()
    {
        Log.d(TAG, "Start IntervalThread" + " " + Thread.currentThread().getName());
        final int myRun;
        final Handler handler;
        synchronized (waitForCaptureEnd) {
            if (!working)
                return;   // cancelled between StartInterval and here: request no handler nobody releases
            myRun = ++run;   // B1: a loop left over from a cancelled run sees the change and ends
            captureDone = false;
            handler = SharedBackgroundHandlerPool.getInstance().requestHandler("IntervalHandler");
            intervalBackgroundHandler = handler;
        }
        // Use handler.post() instead of creating a new Thread for background work
        handler.post(() ->
        {
            Log.d(TAG, "Started IntervalThread" + " " + Thread.currentThread().getName());
            SuperDoWork module = picmodule;
            if (!isCurrent(myRun))
                return;   // cancelled before it started: the cancel released the handler
            armCapture();
            module.SuperDoTheWork();
            awaitCapture(myRun, module);
            boolean captureTimeOver=isIntervalCaptureTimeOver();
            long startTimeCapture = 0;
            long endTimeCapture = 0;
            long captureTime = 0;
            long sleep = 0;
            while (!Thread.currentThread().isInterrupted() && !captureTimeOver && isCurrent(myRun))
            {
                Log.d(TAG, "capturetimeover:"+captureTime + " startimeCapture:"+startTimeCapture + " captureTime:"+captureTime
                        + " timeleftToNextCapture:"+ timeGoneTillNextCapture + " sleepTimeBetweenCapture:" + sleepTimeBetweenCaptures);
                if (timeGoneTillNextCapture < sleepTimeBetweenCaptures /1000) {

                    timeGoneTillNextCapture++;
                    sleep = 1000;
                }
                else {
                    Log.d(TAG, "Start ImageCapture");
                    startTimeCapture = SystemClock.uptimeMillis();
                    armCapture();
                    module.SuperDoTheWork();
                    awaitCapture(myRun, module);
                    if (!isCurrent(myRun))
                        break;
                    endTimeCapture = SystemClock.uptimeMillis();
                    captureTime = endTimeCapture - startTimeCapture;
                    if (captureTime > 0)
                        sleep = 1000 - captureTime;
                    else  sleep = 0;
                    timeGoneTillNextCapture = (int)(captureTime / 1000);
                }
                Log.d(TAG,"IntervalDelayCounter:" + timeGoneTillNextCapture);
                sendMsg();

                if (!Thread.currentThread().isInterrupted() && sleepTimeBetweenCaptures > 0 && sleep > 0) {
                    try {
                        Thread.sleep(sleep);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                captureTimeOver=isIntervalCaptureTimeOver();
                Log.d(TAG,"CaptureTime is Over: " + captureTimeOver);
                if (captureTimeOver && isCurrent(myRun))
                    module.IntervalCaptureIsDone();
            }
            synchronized (waitForCaptureEnd) {
                if (run == myRun) {   // ended on its own (time over): a cancel or a newer run did not
                    working = false;
                    releaseHandlerLocked();
                }
            }
            Log.d(TAG, "Stopped IntervalThread" + " " + Thread.currentThread().getName());
        });
        Log.d(TAG, "IntervalHandler thread started via shared pool");
    }

    private boolean isCurrent(int myRun)
    {
        synchronized (waitForCaptureEnd) {
            return working && run == myRun;
        }
    }

    /** Forgets a save notice left over from the previous capture (a JPEG+DNG frame sends two). */
    private void armCapture()
    {
        synchronized (waitForCaptureEnd) {
            captureDone = false;
        }
    }

    /**
     * Waits until the capture just started has been saved (notifyImageCaptured) and the module has
     * finished it, for at most CAPTURE_WAIT_MS. B1: the wait had no timeout and no flag, so a save
     * that was refused or failed (no notify), or a notify that came before the wait, left the loop
     * asleep forever; a cancel now wakes it too. The module's own working flag is checked as well:
     * a late second notice cannot start the next capture while one is running (that aborted it).
     */
    private void awaitCapture(int myRun, SuperDoWork module)
    {
        synchronized (waitForCaptureEnd) {
            long deadline = SystemClock.uptimeMillis() + CAPTURE_WAIT_MS;
            while ((!captureDone || module.isWorking()) && working && run == myRun) {
                long left = deadline - SystemClock.uptimeMillis();
                if (left <= 0) {
                    Log.d(TAG, "No saved image after " + CAPTURE_WAIT_MS + " ms, going on");
                    break;
                }
                try {
                    // the module's flag sends no notice: look again at least every MODULE_POLL_MS
                    waitForCaptureEnd.wait(Math.min(left, MODULE_POLL_MS));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            captureDone = false;
        }
    }

    private static final long MODULE_POLL_MS = 100;

    public void CancelInterval()
    {
        Log.d(TAG, "Cancel Interval");
        synchronized (waitForCaptureEnd) {
            working = false;
            run++;
            waitForCaptureEnd.notifyAll();   // B1: wake a loop waiting on a capture so it ends now
            releaseHandlerLocked();
        }
        timeGoneTillNextCapture = 0;
        sleepTimeBetweenCaptures = 0;
    }

    /** Gives back the pool handler this run requested, once (caller holds waitForCaptureEnd). */
    private void releaseHandlerLocked()
    {
        if (intervalBackgroundHandler != null)
            SharedBackgroundHandlerPool.getInstance().releaseHandler("IntervalHandler");
        intervalBackgroundHandler = null;
    }

    private void sendMsg()
    {

        String t = "Time:"+String.format("%.2f ", (double) (SystemClock.uptimeMillis() - startTime) /1000 );
        t+= "/"+ fullIntervalCaptureDuration + " NextIn:" + ((sleepTimeBetweenCaptures /1000) - timeGoneTillNextCapture);
        userMessageHandler.sendMSG(t,false);

    }


    private boolean isIntervalCaptureTimeOver()
    {
        return getTimeGoneSinceStart() >= fullIntervalCaptureDuration && fullIntervalCaptureDuration > 0;
    }

    private double getTimeGoneSinceStart()
    {
        long dif = SystemClock.uptimeMillis() - startTime;
        return  (double)(dif /1000) / 60;
    }
}
