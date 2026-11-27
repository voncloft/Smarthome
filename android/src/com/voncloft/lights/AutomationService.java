package com.voncloft.lights;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.media.*;
import android.media.projection.*;
import android.os.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

public class AutomationService extends Service {
  Engine e;
  ScheduledExecutorService scheduler;
  PowerManager.WakeLock wake;
  volatile AudioRecord recorder;
  volatile MediaProjection projection;
  volatile Thread audioThread;
  int online = 0, offline = 0;
  String lastHost = "";
  long nextPing = 0;
  volatile boolean alive;
  @Override
  public void onCreate() {
    super.onCreate();
    e = Engine.get(this);
    alive = true;
    NotificationManager nm = getSystemService(NotificationManager.class);
    nm.createNotificationChannel(new NotificationChannel(
        "automation", "Light automation", NotificationManager.IMPORTANCE_LOW));
  }
  void foreground(int extra) {
    Intent open = new Intent(this, MainActivity.class);
    PendingIntent pi = PendingIntent.getActivity(
        this, 0, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    Intent stop = new Intent(this, AutomationService.class).setAction("stop");
    PendingIntent ps = PendingIntent.getService(
        this, 1, stop, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    Notification n = new Notification.Builder(this, "automation")
                         .setSmallIcon(R.drawable.ic_light)
                         .setContentTitle("Lights automation is running")
                         .setContentText("Routines, presence and desktop sync")
                         .setContentIntent(pi)
                         .setOngoing(true)
                         .addAction(new Notification.Action.Builder(null, "Stop", ps).build())
                         .build();
    if (Build.VERSION.SDK_INT >= 34)
      startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE | extra);
    else if (Build.VERSION.SDK_INT >= 29)
      startForeground(1, n, extra);
    else
      startForeground(1, n);
  }
  @Override
  public int onStartCommand(Intent intent, int flags, int startId) {
    String action = intent == null ? "start" : intent.getAction();
    if ("stop".equals(action)) {
      try {
        e.store.putSetting("automationEnabled", false);
      } catch (Exception ex) {
        e.fail("SAVE", ex);
      }
      stopSelf();
      return START_NOT_STICKY;
    }
    try {
      foreground(0);
      if (wake == null) {
        wake = ((PowerManager) getSystemService(POWER_SERVICE))
                   .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Lights:automation");
        wake.setReferenceCounted(false);
        wake.acquire();
      }
      e.automating = true;
      if (scheduler == null) {
        scheduler = Executors.newSingleThreadScheduledExecutor();
        scheduler.scheduleWithFixedDelay(this::tick, 1, 1, TimeUnit.SECONDS);
        e.log("AUTOMATION", "Started. Stop from the notification or Automation tab.");
        e.refresh(true);
      }
      if ("microphone".equals(action)) {
        foreground(
            Build.VERSION.SDK_INT >= 30 ? ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE : 0);
        startAudio(null);
      }
      if ("playback".equals(action) && Build.VERSION.SDK_INT >= 29) {
        foreground(ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        MediaProjectionManager pm = getSystemService(MediaProjectionManager.class);
        Intent data = intent.getParcelableExtra("projection");
        MediaProjection p = pm.getMediaProjection(Activity.RESULT_OK, data);
        startAudio(p);
      }
      if ("stopAudio".equals(action)) {
        stopAudio();
        foreground(0);
      }
      e.changed("automation");
      return START_STICKY;
    } catch (Exception ex) {
      e.fail("AUTOMATION", ex);
      stopSelf();
      return START_NOT_STICKY;
    }
  }
  void tick() {
    try {
      if (!e.store.settings().optBoolean("automationEnabled"))
        return;
      long now = System.currentTimeMillis();
      if (now >= nextPing) {
        nextPing = now + 8000;
        checkPresence();
      }
      if (!e.sync.phoneOwnsSchedules())
        return;
      Calendar cal = Calendar.getInstance();
      int day = (cal.get(Calendar.DAY_OF_WEEK) + 5) % 7 + 1;
      String time = String.format(
          Locale.ROOT, "%02d:%02d", cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE));
      String date = String.format(Locale.ROOT, "%04d-%02d-%02d", cal.get(Calendar.YEAR),
          cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH));
      android.content.SharedPreferences fired = getSharedPreferences("routine-runs", 0);
      for (JSONObject r : Store.objects(Store.array(e.store.routines(), "routines"))) {
        if (!r.optBoolean("enabled", true) || !time.equals(r.optString("time")))
          continue;
        boolean today = false;
        JSONArray days = Store.array(r, "days");
        for (int i = 0; i < days.length(); i++)
          if (days.optInt(i) == day)
            today = true;
        if (!today)
          continue;
        int condition = r.optInt("phoneCondition", r.optBoolean("requirePhoneOnline") ? 1 : 0);
        if (condition != 0 && (e.presence == null || (condition == 1) != e.presence))
          continue;
        String id = r.optString("id"), stamp = date + " " + time;
        if (stamp.equals(fired.getString(id, "")))
          continue;
        if (e.store.devices().length() == 0) {
          e.refresh(true);
          continue;
        }
        fired.edit().putString(id, stamp).commit();
        e.runRoutine(r);
      }
    } catch (Exception ex) {
      e.fail("AUTOMATION", ex);
    }
  }
  void checkPresence() throws Exception {
    String host = e.store.settings().optString("phoneHost", "192.168.42.2").trim();
    if (!host.matches("[a-zA-Z0-9._:-]{1,253}") || host.startsWith("-"))
      throw new java.io.IOException("Invalid ping host.");
    if (!lastHost.equals(host)) {
      e.presence = null;
      online = offline = 0;
      lastHost = host;
    }
    boolean ok;
    java.lang.Process p = null;
    try {
      p = new ProcessBuilder("/system/bin/ping", "-c", "1", "-W", "2", host)
              .redirectErrorStream(true)
              .start();
      ok = p.waitFor(3, TimeUnit.SECONDS) && p.exitValue() == 0;
    } catch (java.io.IOException ex) {
      ok = InetAddress.getByName(host).isReachable(2000);
    } finally {
      if (p != null)
        p.destroy();
    }
    if (ok) {
      online++;
      offline = 0;
    } else {
      offline++;
      online = 0;
    }
    if (e.presence != null && (e.presence == ok || (ok ? online : offline) < 2))
      return;
    e.presence = ok;
    e.log("PRESENCE", host + " is " + (ok ? "reachable" : "unreachable"));
    for (JSONObject d : Store.objects(e.store.devices())) {
      String room = Store.room(d);
      if (e.groupFlag(ok ? "pingAutoOn" : "pingAutoOff", room)
          && (!e.state(d).has("powerSwitch") || e.isOn(d) != ok))
        e.control(d.optString("device"), "powerSwitch", ok ? 1 : 0, "PRESENCE", ok);
    }
    e.changed("presence");
  }
  synchronized void startAudio(MediaProjection p) throws Exception {
    stopAudio();
    projection = p;
    int size = Math.max(8192,
        AudioRecord.getMinBufferSize(
            44100, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT));
    AudioFormat format = new AudioFormat.Builder()
                             .setSampleRate(44100)
                             .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                             .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                             .build();
    AudioRecord.Builder b =
        new AudioRecord.Builder().setAudioFormat(format).setBufferSizeInBytes(size);
    if (p != null && Build.VERSION.SDK_INT >= 29) {
      p.registerCallback(new MediaProjection.Callback() {
        @Override
        public void onStop() {
          stopAudio();
        }
      }, new Handler(Looper.getMainLooper()));
      b.setAudioPlaybackCaptureConfig(new AudioPlaybackCaptureConfiguration.Builder(p)
              .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
              .addMatchingUsage(AudioAttributes.USAGE_GAME)
              .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
              .build());
    } else
      b.setAudioSource(MediaRecorder.AudioSource.MIC);
    AudioRecord r = b.build();
    if (r.getState() != AudioRecord.STATE_INITIALIZED) {
      r.release();
      throw new java.io.IOException("Could not open audio capture.");
    }
    recorder = r;
    r.startRecording();
    e.audioStatus = p == null ? "Microphone active" : "Phone playback active";
    e.log("AUDIO",
        e.audioStatus + " · only brightness changes; color and temperature are preserved.");
    audioThread = new Thread(() -> audioLoop(r), "LightsAudio");
    audioThread.start();
    e.changed("audio");
  }
  void audioLoop(AudioRecord r) {
    double floor = .01, peak = .1, level = 0;
    long lastTick = 0, lastGlobal = 0, lastLog = 0;
    Map<String, Long> lastDevice = new HashMap<>();
    Map<String, Integer> previous = new HashMap<>();
    int offset = 0;
    short[] buffer = new short[4096];
    try {
      while (alive && recorder == r && !Thread.currentThread().isInterrupted()) {
        int n = r.read(buffer, 0, buffer.length);
        if (n < 0)
          throw new java.io.IOException("Audio capture stopped (" + n + ").");
        if (n == 0)
          continue;
        long now = System.currentTimeMillis();
        JSONObject cfg = e.store.settings();
        if (now - lastTick < Store.clamp(cfg.optInt("audioReactiveIntervalMs", 100), 1, 5000))
          continue;
        lastTick = now;
        double sum = 0;
        for (int i = 0; i < n; i++) {
          double v = buffer[i] / 32768.0;
          sum += v * v;
        }
        double rms = Math.sqrt(sum / n);
        floor = floor * (rms < floor ? .92 : .998) + rms * (rms < floor ? .08 : .002);
        peak = peak * (rms > peak ? .85 : .997) + rms * (rms > peak ? .15 : .003);
        peak = Math.max(peak, floor + .01);
        double normalized = Math.max(0, Math.min(1, (rms - floor) / (peak - floor)));
        level = level * .55 + Math.pow(normalized, .7) * .45;
        List<JSONObject> ds = Store.objects(e.store.devices());
        int sent = 0;
        for (int i = 0; i < ds.size()
            && sent < Store.clamp(cfg.optInt("audioReactiveMaxCommandsPerTick", 1), 1, 20);
            i++) {
          JSONObject d = ds.get((i + offset) % ds.size());
          String id = d.optString("device"), room = Store.room(d);
          Map<String, Integer> pending = e.desired.get(id);
          if (pending != null && Integer.valueOf(0).equals(pending.get("powerSwitch")))
            continue;
          if (!e.groupFlag("audioReactive", room) || !e.isOn(d) || !Govee.supports(d, "brightness"))
            continue;
          int target = Store.clamp(
              (int) Math.round(e.profile(room).optInt("brightness", 100) * (.03 + .97 * level)), 1,
              100);
          if (Math.abs(previous.getOrDefault(id, -100) - target)
                  < Store.clamp(cfg.optInt("audioReactiveBrightnessDeadband", 2), 1, 25)
              || now - lastDevice.getOrDefault(id, 0L)
                  < Store.clamp(cfg.optInt("audioReactivePerDeviceMinMs", 7000), 100, 60000)
              || now - lastGlobal
                  < Store.clamp(cfg.optInt("audioReactiveGlobalMinMs", 500), 10, 10000)
              || e.network.getQueue().size() > 8)
            continue;
          e.command(d, "brightness", target, "AUDIO", false);
          previous.put(id, target);
          lastDevice.put(id, now);
          lastGlobal = now;
          sent++;
        }
        offset++;
        if (now - lastLog > 10000) {
          e.log("AUDIO",
              String.format(Locale.ROOT, "Input level %.3f · brightness factor %.2f", rms,
                  .03 + .97 * level));
          lastLog = now;
        }
      }
    } catch (Exception ex) {
      if (recorder == r)
        e.fail("AUDIO", ex);
    } finally {
      if (recorder == r)
        new Handler(Looper.getMainLooper()).post(this::stopAudio);
    }
  }
  synchronized void stopAudio() {
    AudioRecord r = recorder;
    recorder = null;
    Thread t = audioThread;
    audioThread = null;
    if (t != null)
      t.interrupt();
    if (r != null) {
      try {
        r.stop();
      } catch (Exception ignored) {
      }
      r.release();
    }
    MediaProjection p = projection;
    projection = null;
    if (p != null)
      p.stop();
    e.audioStatus = "Stopped";
    e.changed("audio");
  }
  @Override
  public void onDestroy() {
    alive = false;
    stopAudio();
    if (scheduler != null)
      scheduler.shutdownNow();
    if (wake != null && wake.isHeld())
      wake.release();
    e.automating = false;
    e.log("AUTOMATION", "Stopped on this phone.");
    e.changed("automation");
    super.onDestroy();
  }
  @Override
  public IBinder onBind(Intent i) {
    return null;
  }
}
