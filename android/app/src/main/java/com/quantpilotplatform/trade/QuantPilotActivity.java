package com.quantpilotplatform.trade;

import android.net.Uri;
import com.google.androidbrowserhelper.trusted.LauncherActivity;

public class QuantPilotActivity extends LauncherActivity {
    @Override
    protected Uri getLaunchingUrl() {
        Uri destination = super.getLaunchingUrl();
        if (destination != null && "https".equals(destination.getScheme())
                && getString(R.string.site_host).equals(destination.getHost())
                && destination.getUserInfo() == null
                && (destination.getPort() == -1 || destination.getPort() == 443)) {
            return destination;
        }
        return Uri.parse(getString(R.string.site_url));
    }
}
