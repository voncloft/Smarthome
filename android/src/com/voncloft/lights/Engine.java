package com.voncloft.lights;

import android.content.Context;
import android.os.*;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

final class Engine {
  interface Listener {
    void changed(String kind);
  }
  private static Engine instance;
  static synchronized Engine get(Context c) {
    if (instance == null)
      try {
        instance = new Engine(c);
      } catch (Exception e) {
        throw new IllegalStateException("Could not open saved Lights settings.", e);
      }
    return instance;
  }
  final Store store;
  Govee govee = new Govee();
  final ScheduledExecutorService timer = Executors.newScheduledThreadPool(2);
  final ThreadPoolExecutor network =
      new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new LinkedBlockingQueue<Runnable>(256));
  final ExecutorService infrared = Executors.newSingleThreadExecutor();
  final Handler main = new Handler(Looper.getMainLooper());
  final Set<Listener> listeners = new CopyOnWriteArraySet<>();
  final Map<String, JSONObject> states = new ConcurrentHashMap<>();
  final Map<String, Long> stateTimes = new ConcurrentHashMap<>();
  final Map<String, Map<String, Integer>> desired = new ConcurrentHashMap<>();
  final Map<String, Integer> retries = new ConcurrentHashMap<>();
  final Map<String, Long> nextVerify = new ConcurrentHashMap<>();
  final LinkedList<String> log = new LinkedList<>();
  final SyncClient sync;
  volatile boolean refreshing = false, automating = false;
  volatile Boolean presence = null;
  volatile String audioStatus = "Stopped";
  volatile Future<?> irJob;
  volatile boolean irBusy = false;
  volatile int activeScreens = 0;
  long lastDevices = 0, lastStates = 0, lastSync = 0;
  Engine(Context c) throws Exception {
    store = new Store(c);
    sync = new SyncClient(this);
    timer.scheduleWithFixedDelay(this::tick, 2, 1, TimeUnit.SECONDS);
  }
  void changed(String k) {
    main.post(() -> {
      for (Listener l : listeners) l.changed(k);
    });
  }
  void log(String tag, String message) {
    String key = "";
    try {
      key = store.credential("govee");
    } catch (Exception ignored) {
    }
    if (!key.isEmpty())
      message = message.replace(key, "[REDACTED]");
    String line = new java.text.SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(new Date())
        + "  [" + tag + "] " + message.replace('\n', ' ');
    synchronized (log) {
      log.addFirst(line.length() > 1200 ? line.substring(0, 1200) : line);
      while (log.size() > 500) log.removeLast();
    }
    changed("log");
  }
  List<String> logs() {
    synchronized (log) {
      return new ArrayList<>(log);
    }
  }
  void fail(String tag, Exception ex) {
    log(tag, ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage());
    changed("error");
  }
  void enqueue(Runnable r) {
    try {
      network.execute(r);
    } catch (RejectedExecutionException ex) {
      log("QUEUE", "Too many pending commands. Let current commands finish.");
    }
  }
  void tick() {
    try {
      long now = System.currentTimeMillis();
      if (activeScreens > 0 || automating) {
        if (now - lastSync > 5000) {
          lastSync = now;
          sync.poll();
        }
        if (now - lastDevices > 120000) {
          refresh(true);
        } else if (now - lastStates > 30000) {
          refresh(false);
        }
      }
      verifyTick();
    } catch (Exception e) {
      fail("BACKGROUND", e);
    }
  }
  void refresh(boolean list) {
    if (refreshing)
      return;
    refreshing = true;
    long now = System.currentTimeMillis();
    lastStates = now;
    if (list)
      lastDevices = now;
    enqueue(() -> {
      try {
        String key = store.credential("govee");
        if (key.isEmpty())
          return;
        if (list) {
          JSONArray d = govee.devices(key);
          store.devices(d);
          changed("devices");
        }
        for (JSONObject d : Store.objects(store.devices())) {
          try {
            observe(d, govee.state(d, key));
          } catch (Exception ex) {
            fail("STATE", ex);
          }
          Thread.sleep(120);
        }
        log("STATE", "Bulb states refreshed from Govee.");
      } catch (Exception ex) {
        fail("GOVEE", ex);
      } finally {
        refreshing = false;
        changed("state");
      }
    });
  }
  void observe(JSONObject d, JSONObject state) {
    String id = d.optString("device");
    states.put(id, state);
    stateTimes.put(id, System.currentTimeMillis());
    changed("state");
  }
  JSONObject state(JSONObject d) {
    JSONObject s = states.get(d.optString("device"));
    return s == null ? new JSONObject() : Store.copy(s);
  }
  static boolean on(Object v) {
    return Boolean.TRUE.equals(v) || "1".equals(String.valueOf(v))
        || "on".equalsIgnoreCase(String.valueOf(v)) || "true".equalsIgnoreCase(String.valueOf(v));
  }
  boolean isOn(JSONObject d) {
    return on(state(d).opt("powerSwitch"));
  }
  List<JSONObject> targets(String group) {
    List<JSONObject> l = new ArrayList<>();
    for (JSONObject d : Store.objects(store.devices()))
      if (group.equals("__all__") || Store.room(d).equals(group)
          || d.optString("device").equals(group))
        l.add(d);
    return l;
  }
  List<String> rooms() {
    TreeSet<String> names = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
    for (JSONObject d : Store.objects(store.devices())) names.add(Store.room(d));
    JSONObject ts = store.settings().optJSONObject("tabSettings");
    if (ts != null)
      for (Iterator<String> i = ts.keys(); i.hasNext();) {
        String s = i.next();
        if (!s.equals("__all__") && !s.equals("ALL"))
          names.add(s);
      }
    return new ArrayList<>(names);
  }
  JSONObject profile(String group) {
    JSONObject tabs = store.settings().optJSONObject("tabSettings");
    JSONObject p = tabs == null ? null : tabs.optJSONObject(group);
    if (p == null && tabs != null)
      p = tabs.optJSONObject("__all__");
    return p == null ? Store.obj("brightness", 100, "temperature", 4000, "color", "#ffffff")
                     : Store.copy(p);
  }
  void setProfile(String group, String field, Object value) throws Exception {
    JSONObject c = store.settings(), tabs = c.optJSONObject("tabSettings");
    if (tabs == null)
      tabs = new JSONObject();
    JSONObject p = profile(group);
    p.put(field, value);
    tabs.put(group, p);
    c.put("tabSettings", tabs);
    store.settings(c);
  }
  boolean groupFlag(String prefix, String group) {
    JSONObject c = store.settings();
    boolean all = c.optBoolean(prefix + "AllGroups", false);
    JSONObject per = c.optJSONObject(prefix + "Groups");
    if (group.equals("__all__"))
      return all;
    return all || (per != null && per.optBoolean(group, false));
  }
  void groupFlag(String prefix, String group, boolean v) throws Exception {
    JSONObject c = store.settings();
    if (group.equals("__all__"))
      c.put(prefix + "AllGroups", v);
    else {
      JSONObject per = c.optJSONObject(prefix + "Groups");
      if (per == null)
        per = new JSONObject();
      per.put(group, v);
      c.put(prefix + "Groups", per);
    }
    store.settings(c);
    changed("config");
  }
  void control(String group, String instance, int value, String tag, boolean applyProfile) {
    List<JSONObject> ds = targets(group);
    if (ds.isEmpty()) {
      log(tag, "No bulbs in this group. Refresh devices first.");
      return;
    }
    for (JSONObject d : ds) {
      command(d, instance, value, tag, true);
      if (instance.equals("powerSwitch") && value == 1 && applyProfile) {
        JSONObject p = profile(group.equals(d.optString("device")) ? Store.room(d) : group);
        timer.schedule(() -> {
          command(d, "brightness", p.optInt("brightness", 100), tag, true);
          command(d, "colorTemperatureK", p.optInt("temperature", 4000), tag, true);
          command(d, "colorRgb", color(p.optString("color", "#ffffff")), tag, true);
        }, 1200, TimeUnit.MILLISECONDS);
      }
    }
  }
  static int color(String s) {
    try {
      return Integer.parseInt(s.replace("#", ""), 16) & 0xffffff;
    } catch (Exception ignored) {
      return 0xffffff;
    }
  }
  void command(JSONObject d, String instance, int value, String tag, boolean verify) {
    if (!Govee.supports(d, instance)) {
      log(tag, d.optString("deviceName") + " does not support " + instance);
      return;
    }
    final int v = Govee.constrained(d, instance, value);
    enqueue(() -> {
      try {
        String key = store.credential("govee");
        if (key.isEmpty())
          throw new java.io.IOException(
              "Pair with the desktop or enter your Govee API key in Settings.");
        govee.control(d, instance, v, key);
        String id = d.getString("device");
        log(tag,
            d.optString("deviceName", id) + " → " + instance + "=" + v
                + " · accepted, awaiting bulb state");
        if (verify) {
          Map<String, Integer> m = desired.computeIfAbsent(id, k -> new ConcurrentHashMap<>());
          if (instance.equals("powerSwitch") && v == 0)
            m.clear();
          if (instance.equals("colorRgb"))
            m.remove("colorTemperatureK");
          if (instance.equals("colorTemperatureK"))
            m.remove("colorRgb");
          m.put(instance, v);
          retries.put(id, 12);
          nextVerify.put(id, System.currentTimeMillis() + 2500);
        }
        sync.signal(id);
        changed("state");
        Thread.sleep(180);
      } catch (Exception ex) {
        fail(tag, ex);
      }
    });
  }
  void verifyTick() {
    long now = System.currentTimeMillis();
    for (String id : new ArrayList<>(desired.keySet()))
      if (now >= nextVerify.getOrDefault(id, Long.MAX_VALUE)) {
        nextVerify.put(id, now + Long.MAX_VALUE / 4);
        enqueue(() -> {
          try {
            JSONObject device = null;
            for (JSONObject d : Store.objects(store.devices()))
              if (d.optString("device").equals(id)) {
                device = d;
                break;
              }
            if (device == null) {
              desired.remove(id);
              return;
            }
            JSONObject s = govee.state(device, store.credential("govee"));
            observe(device, s);
            Map<String, Integer> want = desired.get(id);
            if (want == null)
              return;
            boolean good = true;
            for (Map.Entry<String, Integer> w : want.entrySet()) {
              Object actual = s.opt(w.getKey());
              if (actual == null
                  || (!w.getKey().equals("powerSwitch") && s.optInt(w.getKey(), -1) != w.getValue())
                  || (w.getKey().equals("powerSwitch") && on(actual) != (w.getValue() != 0)))
                good = false;
            }
            if (good) {
              desired.remove(id);
              log("VERIFIED", device.optString("deviceName") + " · " + s.toString());
            } else if (retries.merge(id, -1, Integer::sum) <= 0) {
              desired.remove(id);
              log("VERIFY",
                  "State did not match after 12 checks: " + device.optString("deviceName")
                      + " · observed " + s);
            }
          } catch (Exception e) {
            if (retries.merge(id, -1, Integer::sum) <= 0)
              desired.remove(id);
            fail("VERIFY", e);
          } finally {
            nextVerify.put(id, System.currentTimeMillis() + 3000);
            changed("state");
          }
        });
      }
  }
  void saveRoutines(JSONObject root) throws Exception {
    store.routines(root);
    log("ROUTINES", "Saved locally; paired desktop will synchronize automatically.");
    sync.poll();
    changed("routines");
  }
  void runRoutine(JSONObject r) {
    log("ROUTINE", r.optString("name"));
    for (JSONObject a : Store.objects(Store.array(r, "settings")))
      for (JSONObject d : targets(a.optString("group", "__all__"))) {
        boolean power = a.optBoolean("usePower"), off = power && a.optInt("power", 1) == 0;
        if (power)
          command(d, "powerSwitch", off ? 0 : 1, "ROUTINE", true);
        if (off)
          continue;
        Runnable apply = () -> {
          if (a.optBoolean("useBrightness"))
            command(
                d, "brightness", Store.clamp(a.optInt("brightness", 100), 1, 100), "ROUTINE", true);
          if (a.optBoolean("useColor"))
            command(d, "colorRgb", color(a.optString("color", "#ffffff")), "ROUTINE", true);
          else if (a.optBoolean("useTemp"))
            command(d, "colorTemperatureK", Store.clamp(a.optInt("temperature", 4000), 2000, 9000),
                "ROUTINE", true);
        };
        timer.schedule(apply, power ? 1200 : 0, TimeUnit.MILLISECONDS);
      }
  }
  void startIr(String description, IrAction action) {
    if (irBusy) {
      log("IR", "Wait for the current infrared operation or cancel it.");
      return;
    }
    irBusy = true;
    changed("ir");
    irJob = infrared.submit(() -> {
      try {
        log("IR", description);
        action.run();
      } catch (InterruptedException ex) {
        log("IR", "Canceled. Existing saved buttons were kept.");
        Thread.currentThread().interrupt();
      } catch (Exception ex) {
        fail("IR", ex);
      } finally {
        irBusy = false;
        changed("ir");
      }
    });
  }
  interface IrAction {
    void run() throws Exception;
  }
  void cancelIr() {
    Future<?> f = irJob;
    if (f != null)
      f.cancel(true);
  }
  void mergeHubs(List<Broadlink.Hub> found) throws Exception {
    JSONObject root = store.infrared();
    JSONArray hs = Store.array(root, "hubs");
    for (Broadlink.Hub h : found) {
      JSONObject item = null;
      for (JSONObject x : Store.objects(hs))
        if (x.optString("id").equals(h.id))
          item = x;
      if (item == null) {
        item = Store.obj("id", h.id, "name", h.name);
        hs.put(item);
      }
      item.put("host", h.host).put("type", h.type).put("locked", h.locked).put("model", h.name);
    }
    root.put("hubs", hs);
    store.infrared(root);
    log("IR", "Found " + found.size() + " infrared hub(s).");
  }
}
