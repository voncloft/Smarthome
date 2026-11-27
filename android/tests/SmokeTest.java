package com.voncloft.lights;
import android.app.*;
import android.content.*;
import android.os.*;
import android.view.*;
import android.widget.*;
import org.json.*;
import java.util.*;
import java.util.concurrent.*;
public class SmokeTest extends Instrumentation {
  int assertions = 0;
  Engine e;
  MainActivity a;
  Map<String, JSONObject> cloud = new ConcurrentHashMap<>();
  List<JSONObject> sent = new CopyOnWriteArrayList<>();
  void check(boolean ok, String why) {
    assertions++;
    if (!ok)
      throw new AssertionError(why);
  }
  interface Condition {
    boolean test() throws Exception;
  }
  void until(Condition c, String why) throws Exception {
    long end = System.currentTimeMillis() + 15000;
    while (System.currentTimeMillis() < end) {
      if (c.test())
        return;
      Thread.sleep(100);
    }
    throw new AssertionError("Timed out: " + why);
  }
  JSONObject routine(String id, String name) {
    return Store.obj("id", id, "name", name, "time", "23:59", "enabled", true, "phoneCondition", 0,
        "days", new JSONArray(Arrays.asList(1, 2, 3, 4, 5, 6, 7)), "settings",
        new JSONArray().put(Store.obj("group", "Bathroom", "usePower", true, "power", 1,
            "useBrightness", true, "brightness", 40, "useTemp", true, "temperature", 4000,
            "useColor", true, "color", "#ff0000")));
  }
  JSONArray devices() {
    JSONArray d = new JSONArray();
    for (String room : new String[] {"Bathroom", "Bedroom"}) {
      JSONArray caps = new JSONArray();
      for (String instance :
          new String[] {"powerSwitch", "brightness", "colorTemperatureK", "colorRgb"})
        caps.put(Store.obj("instance", instance));
      d.put(Store.obj(
          "device", room, "deviceName", room + " 1", "sku", "H6008", "capabilities", caps));
      cloud.put(room,
          Store.obj("powerSwitch", 0, "brightness", 100, "colorTemperatureK", 4000, "colorRgb",
              0xffffff));
    }
    return d;
  }
  boolean contains(View v, String t) {
    if (v instanceof TextView && ((TextView) v).getText().toString().contains(t))
      return true;
    if (v instanceof ViewGroup)
      for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++)
        if (contains(((ViewGroup) v).getChildAt(i), t))
          return true;
    return false;
  }
  @Override
  public void onCreate(Bundle b) {
    super.onCreate(b);
    start();
  }
  @Override
  public void onStart() {
    Bundle result = new Bundle();
    try {
      e = Engine.get(getTargetContext());
      e.store.sync(new JSONObject());
      e.store.settings(Store.obj(
          "phoneHost", "127.0.0.1", "pingAutoOnAllGroups", false, "audioReactiveAllGroups", false));
      JSONArray ds = devices();
      e.govee = new Govee((path, body, key) -> {
        if (path.equals("user/devices"))
          return Store.obj("data", ds);
        JSONObject payload = body.getJSONObject("payload");
        String id = payload.getString("device");
        if (path.equals("device/state")) {
          JSONArray caps = new JSONArray();
          JSONObject s = cloud.get(id);
          for (Iterator<String> it = s.keys(); it.hasNext();) {
            String k = it.next();
            caps.put(Store.obj("instance", k, "state", Store.obj("value", s.get(k))));
          }
          return Store.obj("payload", Store.obj("capabilities", caps));
        }
        JSONObject cap = payload.getJSONObject("capability");
        sent.add(Store.copy(cap));
        cloud.get(id).put(cap.getString("instance"), cap.getInt("value"));
        return Store.obj("code", 200);
      });
      e.store.credential("govee", "test-only-key");
      e.store.devices(ds);
      e.refresh(true);
      until(() -> !e.refreshing, "initial device states");
      check(e.states.size() == 2, "both bulb states loaded");
      a = (MainActivity) startActivitySync(new Intent(getTargetContext(), MainActivity.class)
              .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
      waitForIdleSync();
      for (String page :
          new String[] {"Lights", "Infrared", "Routines", "Presence & audio", "Settings", "Log"}) {
        runOnMainSync(() -> {
          a.tab = page;
          a.render();
        });
        waitForIdleSync();
        check(a.content.getChildCount() > 0, "screen renders: " + page);
      }
      runOnMainSync(() -> {
        a.tab = "Lights";
        a.render();
      });
      check(contains(a.content, "Brightness") && contains(a.content, "White temperature")
              && contains(a.content, "Choose color"),
          "light controls present");
      e.command(ds.getJSONObject(0), "powerSwitch", 1, "TEST", false);
      until(() -> sent.size() >= 1 && e.network.getActiveCount() == 0, "power control");
      check(cloud.get("Bathroom").optInt("powerSwitch") == 1, "room power applied");
      check(cloud.get("Bedroom").optInt("powerSwitch") == 0, "other room untouched");
      e.command(ds.getJSONObject(0), "brightness", 33, "TEST", false);
      e.command(ds.getJSONObject(0), "colorTemperatureK", 3200, "TEST", false);
      e.command(ds.getJSONObject(0), "colorRgb", 0x552211, "TEST", false);
      until(() -> sent.size() >= 4 && e.network.getActiveCount() == 0, "light commands");
      check(cloud.get("Bathroom").optInt("brightness") == 33
              && cloud.get("Bathroom").optInt("colorRgb") == 0x552211,
          "brightness/color controls");
      JSONObject r = routine("one", "Routine");
      e.runRoutine(r);
      until(()
                -> cloud.get("Bathroom").optInt("brightness") == 40
              && cloud.get("Bathroom").optInt("colorRgb") == 0xff0000,
          "scheduled group actions");
      check(cloud.get("Bathroom").optInt("colorTemperatureK") == 3200,
          "routine color overrides temperature");
      Store.validateRoutines(Store.obj("routines", new JSONArray().put(r)));
      JSONObject b = Store.obj("routines", new JSONArray().put(r)), local = Store.copy(b),
                 remote = Store.copy(b);
      local.getJSONArray("routines").getJSONObject(0).put("name", "Phone");
      remote.getJSONArray("routines").getJSONObject(0).put("name", "Desktop");
      check(SyncClient.merge(b, local, remote).getJSONArray("routines").length() == 2,
          "concurrent edits both preserved");
      runOnMainSync(() -> {
        try {
          a.editRoutine(r);
        } catch (Exception ex) {
          throw new RuntimeException(ex);
        }
      });
      waitForIdleSync();
      check(a.dialogOpen, "routine editor opens");
      sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
      waitForIdleSync();
      e.store.routines(Store.obj("version", 1, "routines", new JSONArray().put(r)));
      String pair = Store.readText(getContext().getAssets().open("pair.json"));
      e.sync.pair(pair);
      until(()
                -> !e.sync.busy && e.sync.status.startsWith("Connected"),
          "TLS paired synchronization");
      check(!e.store.credential("govee").isEmpty(), "account copied through pinned TLS");
      JSONObject snap = e.sync.request("/v1/snapshot", null);
      check(snap.getJSONObject("routines").getJSONArray("routines").length() == 1,
          "phone routine reached desktop");
      JSONObject next = snap.getJSONObject("routines");
      next.getJSONArray("routines").put(routine("two", "Added on desktop"));
      e.sync.request(
          "/v1/routines", Store.obj("base", snap.getString("revision"), "routines", next));
      e.sync.poll();
      until(()
                -> !e.sync.busy && e.store.routines().getJSONArray("routines").length() == 2,
          "desktop routine reached phone");
      long seq = e.sync.request("/v1/snapshot", null).getLong("sequence");
      e.sync.signal("Bathroom");
      until(()
                -> e.sync.request("/v1/snapshot", null).getLong("sequence") > seq,
          "status change signal");
      check(true, "state change notification reaches desktop");
      JSONObject newBulb = Store.obj("device", "Garage", "deviceName", "Garage 1", "sku", "H6008");
      ds.put(newBulb);
      cloud.put("Garage", Store.obj("powerSwitch", 0));
      e.refresh(true);
      until(() -> !e.refreshing && e.store.devices().length() == 3, "new bulb discovery");
      check(e.store.devices().length() == 3, "new account bulb appears automatically");
      e.sync.owner("phone");
      until(() -> e.sync.phoneOwnsSchedules(), "schedule owner phone");
      check(e.sync.phoneOwnsSchedules(), "single scheduler handoff");
      e.sync.owner("desktop");
      until(() -> !e.sync.phoneOwnsSchedules(), "schedule owner desktop");
      JSONObject cfg = e.store.sync();
      String pin = cfg.getString("fingerprint");
      cfg.put("fingerprint", String.join("", Collections.nCopies(64, "0")));
      e.store.sync(cfg);
      boolean rejected = false;
      try {
        e.sync.request("/v1/snapshot", null);
      } catch (Exception expected) {
        rejected = true;
      }
      check(rejected, "wrong TLS certificate rejected");
      cfg.put("fingerprint", pin);
      e.store.sync(cfg);
      runOnMainSync(() -> {
        a.tab = "Presence & audio";
        a.render();
        a.startForegroundService(new Intent(a, AutomationService.class).setAction("start"));
      });
      until(() -> e.automating, "foreground automation start");
      check(e.automating, "background service starts");
      runOnMainSync(()
                        -> a.startForegroundService(
                            new Intent(a, AutomationService.class).setAction("microphone")));
      until(() -> e.audioStatus.equals("Microphone active"), "microphone audio capture");
      check(true, "microphone capture starts");
      runOnMainSync(()
                        -> a.startForegroundService(
                            new Intent(a, AutomationService.class).setAction("stopAudio")));
      until(() -> e.audioStatus.equals("Stopped"), "audio stop");
      check(e.automating, "stopping audio preserves automation");
      runOnMainSync(() -> a.stopService(new Intent(a, AutomationService.class)));
      until(() -> !e.automating, "foreground automation stop");
      runOnMainSync(() -> {
        a.tab = "Lights";
        a.group = "Bathroom";
        a.render();
      });
      waitForIdleSync();
      Thread.sleep(600);
      try (java.io.FileOutputStream pic = new java.io.FileOutputStream(new java.io.File(
               getTargetContext().getExternalFilesDir(null), "lights-preview.png"))) {
        getUiAutomation().takeScreenshot().compress(
            android.graphics.Bitmap.CompressFormat.PNG, 100, pic);
      }
      result.putString("stream",
          "PASS: " + assertions
              + (" assertions; native screens, routine editor, Govee controls, pinned TLS pairing, "
                 + "two-way routines, status notification, schedule ownership, bad-certificate "
                 + "rejection and foreground service.\n"));
      finish(Activity.RESULT_OK, result);
    } catch (Throwable ex) {
      result.putString("stream",
          "FAIL after " + assertions + " assertions: " + android.util.Log.getStackTraceString(ex));
      finish(Activity.RESULT_CANCELED, result);
    }
  }
}
