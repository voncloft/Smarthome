package com.voncloft.lights;
import android.content.*;
public class BootReceiver extends BroadcastReceiver {
  @Override
  public void onReceive(Context c, Intent i) {
    if (!Intent.ACTION_BOOT_COMPLETED.equals(i.getAction()))
      return;
    try {
      Engine e = Engine.get(c);
      if (e.store.settings().optBoolean("resumeAfterBoot")
          && e.store.settings().optBoolean("automationEnabled"))
        c.startForegroundService(new Intent(c, AutomationService.class).setAction("start"));
    } catch (Exception ignored) {
    }
  }
}
