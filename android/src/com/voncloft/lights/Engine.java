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
      new ThreadPoolExecutor(4, 4, 0, TimeUnit.SECONDS, new LinkedBlockingQueue<Runnable>());
  final ControlQueue controls = new ControlQueue(network);
  final ThreadPoolExecutor polling =
      new ThreadPoolExecutor(2, 2, 0, TimeUnit.SECONDS, new LinkedBlockingQueue<Runnable>(64));
  final Object intentLock = new Object();
  final Map<String, String> commandErrors = new ConcurrentHashMap<>();
  final Set<String> verifying = ConcurrentHashMap.newKeySet();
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
  boolean enqueuePoll(Runnable r) {
    try {
      polling.execute(r);
      return true;
    } catch (RejectedExecutionException ex) {
      log("STATE", "Status requests are busy; the next refresh will retry.");
      return false;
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
  synchronized void refresh(boolean list) {
    if (refreshing)
      return;
    refreshing = true;
    long now = System.currentTimeMillis();
    lastStates = now;
    if (list)
      lastDevices = now;
    if (!enqueuePoll(() -> {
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
        })) {
      refreshing = false;
      lastStates = 0;
      if (list)
        lastDevices = 0;
    }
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
    if (field.equals("color") || field.equals("temperature"))
      p.put("colorMode", field);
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
      synchronized (intentLock) {
        queueCommand(d, instance, value, tag, true);
        if (instance.equals("powerSwitch") && value == 1 && applyProfile) {
          JSONObject p = profile(group.equals(d.optString("device")) ? Store.room(d) : group);
          // Reserve these values now: a later manual choice supersedes the same property.
          queueCommand(d, "brightness", p.optInt("brightness", 100), tag, true, 1200);
          if (p.optString("colorMode", "color").equals("temperature"))
            queueCommand(d, "colorTemperatureK", p.optInt("temperature", 4000), tag, true, 1200);
          else
            queueCommand(d, "colorRgb", color(p.optString("color", "#ffffff")), tag, true, 1200);
        }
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
  // All intent changes and verification snapshots use this lock. Never hold it during I/O.
  String controlStatus(String id) {
    String pending = controls.status(id);
    String error = commandErrors.getOrDefault(id, "");
    if (!error.isEmpty())
      return error + (pending.isEmpty() ? "" : " · " + pending);
    return !pending.isEmpty()     ? pending
        : desired.containsKey(id) ? "Accepted · awaiting bulb confirmation"
                                  : "";
  }
  void command(JSONObject d, String instance, int value, String tag, boolean verify) {
    synchronized (intentLock) {
      queueCommand(d, instance, value, tag, verify);
    }
  }
  void queueCommand(JSONObject d, String instance, int value, String tag, boolean verify) {
    queueCommand(d, instance, value, tag, verify, 0);
  }
  void queueCommand(
      JSONObject d, String instance, int value, String tag, boolean verify, long delay) {
    if (!Govee.supports(d, instance)) {
      log(tag, d.optString("deviceName") + " does not support " + instance);
      return;
    }
    String id = d.optString("device");
    int v = Govee.constrained(d, instance, value);
    boolean off = instance.equals("powerSwitch") && v == 0;
    String property = instance.startsWith("color") ? "color" : instance;
    // An earlier observation must not confirm a newly queued action.
    Map<String, Integer> want = new HashMap<>(desired.getOrDefault(id, Collections.emptyMap()));
    if (off)
      want.clear();
    want.remove(instance);
    if (property.equals("color")) {
      want.remove("colorRgb");
      want.remove("colorTemperatureK");
    }
    if (want.isEmpty())
      desired.remove(id);
    else
      desired.put(id, Collections.unmodifiableMap(want));
    commandErrors.remove(id);
    try {
      ControlQueue.Command pending = controls.submit(id, property, off, delay > 0,
          command -> sendControl(command, d, instance, v, tag, verify));
      if (delay > 0)
        timer.schedule(() -> {
          controls.retry(pending);
          changed("state");
        }, delay, TimeUnit.MILLISECONDS);
    } catch (RejectedExecutionException ex) {
      commandErrors.put(id, "Control failed: " + ex.getMessage());
      fail(tag, ex);
    }
    changed("state");
  }
  void sendControl(ControlQueue.Command command, JSONObject d, String instance, int value,
      String tag, boolean verify) {
    String id = command.device;
    synchronized (intentLock) {
      if (!controls.current(command))
        return;
      command.status = "Sending";
      command.attempts++;
      changed("state");
    }
    try {
      String key = store.credential("govee");
      if (key.isEmpty())
        throw new IllegalStateException(
            "Pair with the desktop or enter your Govee API key in Settings.");
      govee.control(d, instance, value, key);
      synchronized (intentLock) {
        if (controls.current(command)) {
          log(tag,
              d.optString("deviceName", id) + " → " + instance + "=" + value
                  + " · accepted, awaiting bulb state");
          if (verify) {
            Map<String, Integer> want =
                new HashMap<>(desired.getOrDefault(id, Collections.emptyMap()));
            if (instance.equals("powerSwitch") && value == 0)
              want.clear();
            if (instance.startsWith("color")) {
              want.remove("colorRgb");
              want.remove("colorTemperatureK");
            }
            want.put(instance, value);
            desired.put(id, Collections.unmodifiableMap(want));
            retries.put(id, 12);
            nextVerify.put(id, System.currentTimeMillis() + 2500);
          }
          controls.complete(command);
        }
      }
      sync.signal(id);
    } catch (Exception ex) {
      synchronized (intentLock) {
        if (!controls.current(command))
          return;
        long delay = Govee.retryDelay(ex, command.attempts);
        long age = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - command.created);
        if (delay >= 0 && delay <= 30000 && age + delay < 60000) {
          command.status = "Retrying in " + ((delay + 999) / 1000) + "s";
          log(tag,
              d.optString("deviceName", id) + " · " + command.status + " (attempt "
                  + (command.attempts + 1) + "/3): " + ex.getMessage());
          timer.schedule(() -> {
            controls.retry(command);
            changed("state");
          }, delay, TimeUnit.MILLISECONDS);
        } else {
          controls.complete(command);
          commandErrors.put(id,
              "Control failed: "
                  + (ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage()));
          fail(tag, ex);
        }
      }
    } finally {
      changed("state");
    }
  }
  void verifyTick() {
    long now = System.currentTimeMillis();
    for (String id : new ArrayList<>(desired.keySet())) {
      if (now < nextVerify.getOrDefault(id, Long.MAX_VALUE) || !verifying.add(id))
        continue;
      if (!enqueuePoll(() -> verifyState(id)))
        verifying.remove(id);
    }
  }
  void verifyState(String id) {
    Map<String, Integer> want = desired.get(id);
    try {
      if (want == null)
        return;
      JSONObject device = null;
      for (JSONObject d : Store.objects(store.devices()))
        if (d.optString("device").equals(id)) {
          device = d;
          break;
        }
      if (device == null) {
        synchronized (intentLock) {
          desired.remove(id, want);
        }
        return;
      }
      JSONObject state = govee.state(device, store.credential("govee"));
      observe(device, state);
      synchronized (intentLock) {
        if (desired.get(id) != want)
          return;
        boolean good = !state.has("online") || on(state.opt("online"));
        for (Map.Entry<String, Integer> w : want.entrySet()) {
          Object actual = state.opt(w.getKey());
          if (actual == null
              || (!w.getKey().equals("powerSwitch") && state.optInt(w.getKey(), -1) != w.getValue())
              || (w.getKey().equals("powerSwitch") && on(actual) != (w.getValue() != 0)))
            good = false;
        }
        if (good) {
          desired.remove(id);
          log("VERIFIED", device.optString("deviceName") + " · " + state);
        } else if (retries.merge(id, -1, Integer::sum) <= 0) {
          desired.remove(id);
          commandErrors.put(
              id, "Bulb did not confirm the requested change. Check its connection and try again.");
          log("VERIFY",
              "State did not match after 12 checks: " + device.optString("deviceName")
                  + " · observed " + state);
        }
      }
    } catch (Exception ex) {
      synchronized (intentLock) {
        if (want != null && desired.get(id) == want && retries.merge(id, -1, Integer::sum) <= 0) {
          desired.remove(id);
          commandErrors.put(
              id, "Could not confirm bulb state. Check its connection and try again.");
        }
      }
      fail("VERIFY", ex);
    } finally {
      nextVerify.put(id, System.currentTimeMillis() + 5000);
      verifying.remove(id);
      changed("state");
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
        synchronized (intentLock) {
          boolean power = a.optBoolean("usePower"), off = power && a.optInt("power", 1) == 0;
          if (power)
            queueCommand(d, "powerSwitch", off ? 0 : 1, "ROUTINE", true);
          if (off)
            continue;
          long delay = power ? 1200 : 0;
          if (a.optBoolean("useBrightness"))
            queueCommand(d, "brightness", Store.clamp(a.optInt("brightness", 100), 1, 100),
                "ROUTINE", true, delay);
          if (a.optBoolean("useColor"))
            queueCommand(
                d, "colorRgb", color(a.optString("color", "#ffffff")), "ROUTINE", true, delay);
          else if (a.optBoolean("useTemp"))
            queueCommand(d, "colorTemperatureK",
                Store.clamp(a.optInt("temperature", 4000), 2000, 9000), "ROUTINE", true, delay);
        }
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
