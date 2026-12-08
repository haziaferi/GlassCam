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

package glasscam.utils;

import android.annotation.SuppressLint;
import android.content.Context;
import android.location.Location;
import android.location.LocationListener;
import android.os.Bundle;
import android.os.SystemClock;

import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleObserver;
import androidx.lifecycle.OnLifecycleEvent;

import glasscam.ActivityAbstract;
import glasscam.cam.ui.handler.UserMessageHandler;
import glasscam.settings.SettingKeys;
import glasscam.settings.SettingsManager;

/**
 * Created by troop on 02.08.2016.
 */
public class LocationManager implements LocationListener, LifecycleObserver
{
    private final String TAG = LocationManager.class.getSimpleName();
    private final android.location.LocationManager locationManager;
    private volatile Location currentLocation;   // set on the main looper, read on the camera thread
    private boolean isStarted = false;
    private final SettingsManager settingsManager;
    private final UserMessageHandler userMessageHandler;

    public LocationManager(Context context,SettingsManager settingsManager,UserMessageHandler userMessageHandler)
    {
        locationManager = (android.location.LocationManager) context.getSystemService(Context.LOCATION_SERVICE);
        this.settingsManager = settingsManager;
        this.userMessageHandler = userMessageHandler;
    }

    /** The fix to tag a capture with, or null when the last one has grown stale (F7). */
    public Location getCurrentLocation()
    {
        Location location = currentLocation;
        return isFresh(location) ? location : null;
    }

    @OnLifecycleEvent(Lifecycle.Event.ON_PAUSE)
    public void onPause()
    {
        stopLocationListining();
    }

    // C21: pausing stops the listener, so resuming starts it again when the setting is on and the
    // permission granted (startListing checks both). Until 4.3.105 nothing restarted it: after any
    // trip to the background, stills had no geotag until the row was toggled.
    @OnLifecycleEvent(Lifecycle.Event.ON_RESUME)
    public void onResume()
    {
        startListing();
    }


    @SuppressLint("MissingPermission")
    public void stopLocationListining()
    {
        Log.d(TAG, "stop location");
        locationManager.removeUpdates(this);
        currentLocation = null;
        isStarted = false;
    }

    public void startListing()
    {
        boolean isON = settingsManager.getGlobal(SettingKeys.LOCATION_MODE).get();
        boolean permissiongranted = ActivityAbstract.permissionManager().isPermissionGranted(PermissionManager.Permissions.Location);
        if (isON && permissiongranted)
            startLocationListing();
    }


    @SuppressLint("MissingPermission")
    private void startLocationListing()
    {
        Log.d(TAG, "start location");
        isStarted = true;
        boolean gps = locationManager.isProviderEnabled(android.location.LocationManager.GPS_PROVIDER);
        boolean network = locationManager.isProviderEnabled(android.location.LocationManager.NETWORK_PROVIDER);
        Log.d(TAG, "Gps:"+gps + "Network:"+network);
        if (gps || network)
        {

            Location locnet = null;
            Location locgps = null;
            int updateDistance = 0;
            int updateTime = 0;
            if (network)
            {
                locationManager.requestLocationUpdates(android.location.LocationManager.NETWORK_PROVIDER,
                        updateTime,
                        updateDistance,
                        this);
                locnet = locationManager.getLastKnownLocation(android.location.LocationManager.NETWORK_PROVIDER);
            }
            if(gps)
            {
                locationManager.requestLocationUpdates(android.location.LocationManager.GPS_PROVIDER,
                        updateTime,
                        updateDistance,
                        this);
                locgps = locationManager.getLastKnownLocation(android.location.LocationManager.GPS_PROVIDER);
            }
            currentLocation = getBetterLocation(locgps,locnet);
        }
        else
        {
            userMessageHandler.sendMSG("Gps and Network are deactivated",true);
            Log.d(TAG, "Gps and Network are deactivated");
        }
    }

    /**
     * F7: the better of two fixes, or null when neither is fresh. Until 4.3.106 two fixes were never
     * aged (a last-known fix from days ago could win), the accuracy test was inverted (the wider
     * radius won), and a single fix had to be under 300 ms old, so most new fixes were dropped.
     * Age is measured on the elapsed-realtime clock, which the device's wall clock cannot skew.
     */
    static Location getBetterLocation(Location location1, Location location2)
    {
        boolean fresh1 = isFresh(location1);
        boolean fresh2 = isFresh(location2);
        if (!fresh1)
            return fresh2 ? location2 : null;
        if (!fresh2)
            return location1;
        long newerBy = location2.getElapsedRealtimeNanos() - location1.getElapsedRealtimeNanos();
        if (newerBy > SIGNIFICANTLY_NEWER_NS)
            return location2;   // the old one may be far from where the person is now
        if (newerBy < -SIGNIFICANTLY_NEWER_NS)
            return location1;
        float radius1 = location1.hasAccuracy() ? location1.getAccuracy() : Float.MAX_VALUE;
        float radius2 = location2.hasAccuracy() ? location2.getAccuracy() : Float.MAX_VALUE;
        if (radius1 != radius2)
            return radius1 < radius2 ? location1 : location2;   // the smaller radius is the more accurate fix
        return newerBy >= 0 ? location2 : location1;
    }

    private static boolean isFresh(Location location)
    {
        if (location == null)
            return false;
        long ageNs = SystemClock.elapsedRealtimeNanos() - location.getElapsedRealtimeNanos();
        return ageNs >= 0 && ageNs <= MAX_FIX_AGE_NS;
    }

    /** A fix older than this is not where the photo is taken: no geotag beats a wrong one. */
    private static final long MAX_FIX_AGE_NS = 5L * 60 * 1_000_000_000L;
    /** Within this, two fixes count as simultaneous and accuracy decides. */
    private static final long SIGNIFICANTLY_NEWER_NS = 30L * 1_000_000_000L;

    @Override
    public void onLocationChanged(Location location) {
        if (isStarted)
            currentLocation = getBetterLocation(currentLocation,location);
        else
            currentLocation = null;
        Log.d(TAG, "onLocationChanged:" + (currentLocation == null) + " isListing:" + isStarted);
    }

    @Override
    public void onStatusChanged(String s, int i, Bundle bundle) {

    }

    @Override
    public void onProviderEnabled(String s) {

    }

    @Override
    public void onProviderDisabled(String s) {

    }
}
