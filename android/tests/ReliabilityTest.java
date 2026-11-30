package com.voncloft.lights;

import java.net.SocketTimeoutException;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.json.*;

/** Fault injection against the actual Android Engine; no physical lights or cloud requests. */
final class ReliabilityTest {
  final SmokeTest t;
  final Engine e;
  final Govee normal;
  final JSONObject bulb;
  ReliabilityTest(SmokeTest test) throws Exception {
    t = test;
    e = t.e;
    normal = e.govee;
    bulb = e.store.devices().getJSONObject(0);
  }
  void check(boolean value, String message) {
    t.check(value, message);
  }
  void idle() throws Exception {
    t.until(() -> e.controls.size() == 0 && e.network.getActiveCount() == 0, "controls finish");
  }
  void reset() throws Exception {
    idle();
    e.govee = normal;
    e.desired.clear();
    e.commandErrors.clear();
    t.sent.clear();
  }
  void await(CountDownLatch latch) throws Exception {
    if (!latch.await(8, TimeUnit.SECONDS))
      throw new AssertionError("Test latch timed out");
  }
  boolean quick(SmokeTest.Condition c) throws Exception {
    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
    while (System.nanoTime() < end) {
      if (c.test())
        return true;
      Thread.sleep(20);
    }
    return false;
  }
  void run() throws Exception {
    int screens = e.activeScreens;
    e.activeScreens = 0;
    try {
      t.until(() -> !e.refreshing && e.polling.getActiveCount() == 0, "initial polls finish");
      reset();
      blockedRefresh();
      independentBulbsAndOff();
      latestColor();
      retryAndErrors();
      cancelRetry();
      deferredProfiles();
      verificationRace();
      pollingSaturation();
    } finally {
      e.govee = normal;
      e.activeScreens = screens;
    }
    reset();
    for (JSONObject state : t.cloud.values()) {
      state.put("powerSwitch", 0)
          .put("brightness", 100)
          .put("colorTemperatureK", 4000)
          .put("colorRgb", 0xffffff);
    }
  }
  void blockedRefresh() throws Exception {
    CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
    e.govee = new Govee((path, body, key) -> {
      if (path.equals("device/state")) {
        entered.countDown();
        await(release);
      }
      return normal.transport.request(path, body, key);
    });
    for (JSONObject state : t.cloud.values()) state.put("powerSwitch", 1);
    try {
      e.refresh(false);
      await(entered);
      e.control("__all__", "powerSwitch", 0, "TEST", false);
      check(quick(()
                      -> t.cloud.get("Bathroom").optInt("powerSwitch") == 0
                    && t.cloud.get("Bedroom").optInt("powerSwitch") == 0),
          "room Off reaches every bulb while a status request is still blocked");
      e.control("Bathroom", "colorRgb", 0x123456, "TEST", false);
      check(quick(() -> t.cloud.get("Bathroom").optInt("colorRgb") == 0x123456),
          "color also bypasses a blocked refresh");
      check(e.refreshing, "controls completed before blocked status request was released");
    } finally {
      release.countDown();
    }
    t.until(() -> !e.refreshing, "blocked refresh finishes");
    reset();
  }
  void independentBulbsAndOff() throws Exception {
    CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
    AtomicBoolean first = new AtomicBoolean(true);
    e.govee = new Govee((path, body, key) -> {
      if (path.equals("device/control")
          && body.getJSONObject("payload").getString("device").equals("Bathroom")
          && first.getAndSet(false)) {
        entered.countDown();
        await(release);
      }
      return normal.transport.request(path, body, key);
    });
    try {
      e.control("__all__", "powerSwitch", 1, "TEST", false);
      await(entered);
      check(quick(() -> t.cloud.get("Bedroom").optInt("powerSwitch") == 1),
          "one slow bulb does not stall another bulb in the same group");
      check(e.controlStatus("Bathroom").contains("Sending"),
          "in-flight command has visible feedback");
      t.runOnMainSync(() -> {
        t.a.group = "__all__";
        t.a.render();
      });
      t.settle();
      check(t.contains(t.a.content, "Sending") && t.contains(t.a.content, "bulb(s) pending"),
          "individual and group controls display pending state");
      e.control("Bathroom", "brightness", 27, "TEST", false);
      e.control("Bathroom", "colorRgb", 0xff00ff, "TEST", false);
      e.control("Bathroom", "powerSwitch", 0, "TEST", false);
    } finally {
      release.countDown();
    }
    idle();
    check(t.cloud.get("Bathroom").optInt("powerSwitch") == 0, "newer Off wins over in-flight On");
    check(t.sent.stream().noneMatch(c
              -> c.optString("instance").equals("brightness")
                  || c.optString("instance").equals("colorRgb")),
        "Off cancels older queued profile values");
    reset();
  }
  void latestColor() throws Exception {
    CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
    AtomicBoolean first = new AtomicBoolean(true);
    e.govee = new Govee((path, body, key) -> {
      if (path.equals("device/control") && first.getAndSet(false)) {
        entered.countDown();
        await(release);
      }
      return normal.transport.request(path, body, key);
    });
    try {
      e.command(bulb, "brightness", 31, "TEST", false);
      await(entered);
      for (int i = 0; i < 40; i++) e.command(bulb, "colorRgb", i, "TEST", false);
      e.command(bulb, "colorTemperatureK", 3500, "TEST", false);
      e.command(bulb, "colorRgb", 0x224466, "TEST", false);
      check(e.controls.size() == 2, "rapid color changes coalesce to one waiting color");
    } finally {
      release.countDown();
    }
    idle();
    check(
        t.cloud.get("Bathroom").optInt("colorRgb") == 0x224466, "latest selected color is applied");
    check(t.sent.size() == 2, "superseded colors and white mode are not transmitted");
    reset();
  }
  void retryAndErrors() throws Exception {
    AtomicInteger calls = new AtomicInteger();
    e.govee = new Govee((path, body, key) -> {
      if (path.equals("device/control") && calls.incrementAndGet() == 1)
        throw new SocketTimeoutException("simulated connection loss");
      return normal.transport.request(path, body, key);
    });
    e.command(bulb, "brightness", 42, "TEST", true);
    check(quick(() -> e.controlStatus("Bathroom").contains("Retrying")),
        "temporary failure shows retry feedback");
    idle();
    check(calls.get() == 2 && t.cloud.get("Bathroom").optInt("brightness") == 42,
        "temporary network failure retries successfully");
    check(e.desired.containsKey("Bathroom"), "accepted command awaits actual bulb confirmation");
    reset();

    List<Long> times = new CopyOnWriteArrayList<>();
    e.govee = new Govee((path, body, key) -> {
      if (path.equals("device/control")) {
        times.add(System.nanoTime());
        if (times.size() == 1)
          throw new Govee.ApiException(429, "test rate limit", 2200);
      }
      return normal.transport.request(path, body, key);
    });
    e.command(bulb, "colorRgb", 0x334455, "TEST", false);
    idle();
    check(times.size() == 2 && TimeUnit.NANOSECONDS.toMillis(times.get(1) - times.get(0)) >= 2200,
        "rate-limited controls honor the server retry delay");
    check(Govee.retryAfter("4") == 4000 && Govee.retryAfter("invalid") == 0,
        "Retry-After seconds and invalid headers handled");
    check(Govee.retryDelay(new javax.net.ssl.SSLException("test"), 1) == -1,
        "TLS failures are not repeatedly retried");
    reset();

    calls.set(0);
    e.govee = new Govee((path, body, key) -> {
      if (path.equals("device/control")) {
        calls.incrementAndGet();
        throw new Govee.ApiException(401, "test key rejected", 0);
      }
      return normal.transport.request(path, body, key);
    });
    e.command(bulb, "powerSwitch", 0, "TEST", true);
    idle();
    check(calls.get() == 1 && e.controlStatus("Bathroom").contains("Control failed"),
        "permanent API errors fail visibly without retrying");
    check(!e.desired.containsKey("Bathroom"), "failed request never appears accepted");
    t.runOnMainSync(() -> t.a.render());
    t.settle();
    check(t.contains(t.a.content, "Control failed") && t.contains(t.a.content, "need attention"),
        "group and bulb show actionable failure instead of silent no-response");
    reset();

    calls.set(0);
    e.govee = new Govee((path, body, key) -> {
      if (path.equals("device/control")) {
        calls.incrementAndGet();
        throw new SocketTimeoutException("test persistent outage");
      }
      return normal.transport.request(path, body, key);
    });
    e.command(bulb, "powerSwitch", 1, "TEST", true);
    idle();
    check(calls.get() == 3 && e.commandErrors.containsKey("Bathroom"),
        "persistent outage stops after three attempts and reports failure");
    reset();
  }
  void cancelRetry() throws Exception {
    AtomicInteger onCalls = new AtomicInteger();
    e.govee = new Govee((path, body, key) -> {
      if (path.equals("device/control")) {
        JSONObject cap = body.getJSONObject("payload").getJSONObject("capability");
        if (cap.optString("instance").equals("powerSwitch") && cap.optInt("value") == 1) {
          onCalls.incrementAndGet();
          throw new Govee.ApiException(503, "test unavailable", 1800);
        }
      }
      return normal.transport.request(path, body, key);
    });
    e.control("Bathroom", "powerSwitch", 1, "TEST", true);
    check(
        quick(() -> e.controlStatus("Bathroom").contains("Retrying")), "old On enters retry delay");
    e.control("Bathroom", "powerSwitch", 0, "TEST", false);
    idle();
    Thread.sleep(2100);
    idle();
    check(onCalls.get() == 1 && t.cloud.get("Bathroom").optInt("powerSwitch") == 0,
        "Off cancels older On retries and its deferred profile");
    check(t.sent.size() == 1 && t.sent.get(0).optInt("value") == 0,
        "only Off is sent after canceling the failed On");
    reset();
  }
  void deferredProfiles() throws Exception {
    e.setProfile("Bathroom", "color", "#ff0000");
    e.control("Bathroom", "powerSwitch", 1, "TEST", true);
    e.control("Bathroom", "colorRgb", 0x00ff00, "TEST", false);
    idle();
    Thread.sleep(1400);
    idle();
    check(t.cloud.get("Bathroom").optInt("colorRgb") == 0x00ff00
            && t.sent.stream().noneMatch(
                c -> c.optString("instance").equals("colorRgb") && c.optInt("value") == 0xff0000),
        "new color supersedes the older delayed profile color");
    check(t.sent.stream().anyMatch(c -> c.optString("instance").equals("brightness")),
        "changing color preserves the profile's independent brightness control");
    reset();
    e.runRoutine(t.routine("cancel", "Cancel test"));
    e.control("Bathroom", "powerSwitch", 0, "TEST", false);
    idle();
    Thread.sleep(1400);
    idle();
    check(t.sent.stream().noneMatch(c -> !c.optString("instance").equals("powerSwitch")),
        "manual Off cancels delayed routine brightness and color");
    reset();
    e.setProfile("Bathroom", "temperature", 3300);
    e.control("Bathroom", "powerSwitch", 1, "TEST", true);
    t.until(
        () -> t.cloud.get("Bathroom").optInt("colorTemperatureK") == 3300, "white profile applied");
    idle();
    check(t.sent.stream().noneMatch(c -> c.optString("instance").equals("colorRgb")),
        "On restores selected white mode without overwriting it with RGB");
    reset();
    JSONObject overlap = t.routine("overlap", "Overlapping room actions");
    overlap.getJSONArray("settings")
        .put(Store.obj("group", "Bathroom", "useColor", true, "color", "#123abc"));
    e.runRoutine(overlap);
    idle();
    check(t.cloud.get("Bathroom").optInt("brightness") == 40
            && t.cloud.get("Bathroom").optInt("colorRgb") == 0x123abc,
        "overlapping routine actions keep independent properties and use the newest color");
    check(t.sent.stream().noneMatch(
              c -> c.optString("instance").equals("colorRgb") && c.optInt("value") == 0xff0000),
        "earlier delayed routine color cannot overwrite a later action");
    reset();
  }
  void verificationRace() throws Exception {
    e.command(bulb, "brightness", 10, "TEST", true);
    idle();
    CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
    AtomicBoolean first = new AtomicBoolean(true);
    e.govee = new Govee((path, body, key) -> {
      JSONObject response = normal.transport.request(path, body, key);
      if (path.equals("device/state") && first.getAndSet(false)) {
        entered.countDown();
        await(release);
      }
      return response;
    });
    e.nextVerify.put("Bathroom", Long.MAX_VALUE);
    Future<?> old = e.polling.submit(() -> e.verifyState("Bathroom"));
    try {
      await(entered);
      e.command(bulb, "brightness", 20, "TEST", true);
      idle();
    } finally {
      release.countDown();
    }
    old.get(3, TimeUnit.SECONDS);
    check(e.desired.containsKey("Bathroom") && e.desired.get("Bathroom").get("brightness") == 20,
        "old verification response cannot confirm a newer command");
    e.govee = new Govee((path, body, key) -> {
      JSONObject response = normal.transport.request(path, body, key);
      if (path.equals("device/state"))
        response.getJSONObject("payload")
            .getJSONArray("capabilities")
            .put(Store.obj("instance", "online", "state", Store.obj("value", false)));
      return response;
    });
    e.verifyState("Bathroom");
    check(e.desired.containsKey("Bathroom"),
        "offline historical state cannot confirm a live control");
    e.govee = normal;
    e.verifyState("Bathroom");
    check(!e.desired.containsKey("Bathroom"), "matching online state confirms the newest control");
    reset();
  }
  void pollingSaturation() throws Exception {
    t.until(
        () -> e.polling.getActiveCount() == 0 && e.polling.getQueue().isEmpty(), "polling idle");
    CountDownLatch entered = new CountDownLatch(2), release = new CountDownLatch(1);
    Runnable block = () -> {
      entered.countDown();
      try {
        await(release);
      } catch (Exception ex) {
        throw new RuntimeException(ex);
      }
    };
    try {
      e.polling.execute(block);
      e.polling.execute(block);
      await(entered);
      for (int i = 0; i < 64; i++) e.polling.execute(() -> {});
      e.refresh(true);
      check(!e.refreshing, "rejected refresh clears busy flag instead of getting stuck");
      e.desired.put("Bathroom", Collections.singletonMap("brightness", 20));
      e.nextVerify.put("Bathroom", 0L);
      e.verifyTick();
      check(!e.verifying.contains("Bathroom"), "rejected verification remains eligible to retry");
    } finally {
      release.countDown();
    }
    t.until(()
                -> e.polling.getActiveCount() == 0 && e.polling.getQueue().isEmpty(),
        "saturated polling drains");
    e.refresh(true);
    t.until(() -> !e.refreshing, "refresh recovers after saturation");
    check(e.states.size() >= 2, "refresh resumes normally after queue pressure");
    reset();
  }
}
