package com.voncloft.lights;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.*;
import android.text.InputType;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;
import org.json.*;

public class MainActivity extends Activity implements Engine.Listener {
  static final int BG = 0xff10141c, CARD = 0xff1c2532, TEXT = 0xffedf1f7, MUTED = 0xffacb9cb,
                   ACCENT = 0xffffcc66;
  Engine e;
  LinearLayout root, content;
  ScrollView scroll;
  Bundle scrollPositions = new Bundle();
  String renderedPage = "";
  ViewTreeObserver.OnPreDrawListener scrollRestore;
  TextView subtitle, status;
  String tab = "Lights", group = "__all__", hubId = "", remoteId = "";
  ArrayList<Runnable> stateViews = new ArrayList<>();
  boolean dialogOpen = false;
  String exportText = "", pendingAudio = "";
  interface Action {
    void run() throws Exception;
  }
  interface IntAction {
    void run(int n) throws Exception;
  }
  interface TextAction {
    void run(String s) throws Exception;
  }
  @Override
  public void onCreate(Bundle saved) {
    super.onCreate(saved);
    try {
      e = Engine.get(this);
    } catch (Exception ex) {
      TextView t = new TextView(this);
      t.setText("Could not open saved Lights settings. " + ex.getMessage());
      setContentView(t);
      return;
    }
    if (saved != null) {
      tab = saved.getString("tab", "Lights");
      group = saved.getString("group", "__all__");
      hubId = saved.getString("hub", "");
      remoteId = saved.getString("remote", "");
      Bundle positions = saved.getBundle("scrollPositions");
      if (positions != null)
        scrollPositions = positions;
    }
    build();
  }
  @Override
  protected void onSaveInstanceState(Bundle b) {
    super.onSaveInstanceState(b);
    b.putString("tab", tab);
    b.putString("group", group);
    b.putString("hub", hubId);
    b.putString("remote", remoteId);
    rememberScroll();
    b.putBundle("scrollPositions", scrollPositions);
  }
  @Override
  public void onResume() {
    super.onResume();
    if (e == null)
      return;
    e.activeScreens++;
    e.listeners.add(this);
    e.refresh(true);
    e.sync.poll();
  }
  @Override
  public void onPause() {
    if (e != null) {
      e.activeScreens = Math.max(0, e.activeScreens - 1);
      e.listeners.remove(this);
    }
    super.onPause();
  }
  int dp(float n) {
    return (int) (n * getResources().getDisplayMetrics().density + .5f);
  }
  void act(Action a) {
    try {
      a.run();
    } catch (Exception ex) {
      e.fail("APP", ex);
      Toast.makeText(this, ex.getMessage(), Toast.LENGTH_LONG).show();
    }
  }
  LinearLayout column() {
    LinearLayout l = new LinearLayout(this);
    l.setOrientation(LinearLayout.VERTICAL);
    return l;
  }
  LinearLayout row() {
    LinearLayout l = new LinearLayout(this);
    l.setOrientation(LinearLayout.HORIZONTAL);
    l.setGravity(Gravity.CENTER_VERTICAL);
    return l;
  }
  GradientDrawable bg(int color, int radius) {
    GradientDrawable d = new GradientDrawable();
    d.setColor(color);
    d.setCornerRadius(dp(radius));
    return d;
  }
  TextView text(LinearLayout parent, String value, int size, int color) {
    TextView t = new TextView(this);
    t.setText(value);
    t.setTextSize(size);
    t.setTextColor(color);
    t.setPadding(0, dp(4), 0, dp(6));
    parent.addView(t);
    return t;
  }
  TextView title(LinearLayout p, String s) {
    TextView t = text(p, s, 20, TEXT);
    t.setTypeface(null, Typeface.BOLD);
    return t;
  }
  Button button(LinearLayout parent, String label, Action a) {
    Button b = new Button(this);
    b.setText(label);
    b.setAllCaps(false);
    b.setTextSize(14);
    b.setMinHeight(dp(48));
    b.setPadding(dp(8), 0, dp(8), 0);
    b.setTextColor(TEXT);
    b.setOnClickListener(v -> act(a));
    if (parent.getOrientation() == LinearLayout.HORIZONTAL)
      parent.addView(b, new LinearLayout.LayoutParams(0, dp(52), 1));
    else
      parent.addView(b, new LinearLayout.LayoutParams(-1, dp(52)));
    return b;
  }
  LinearLayout card(String name) {
    return card(content, name);
  }
  LinearLayout card(LinearLayout parent, String name) {
    LinearLayout c = column();
    c.setPadding(dp(16), dp(12), dp(16), dp(14));
    c.setBackground(bg(CARD, 16));
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
    lp.setMargins(0, dp(6), 0, dp(8));
    parent.addView(c, lp);
    if (name != null)
      title(c, name);
    return c;
  }
  EditText input(LinearLayout p, String label, String value, boolean number) {
    if (!label.isEmpty())
      text(p, label, 13, MUTED);
    EditText f = new EditText(this);
    f.setText(value);
    f.setSingleLine(true);
    f.setTextColor(TEXT);
    f.setTextSize(16);
    f.setMinHeight(dp(48));
    f.setInputType(number ? InputType.TYPE_CLASS_NUMBER : InputType.TYPE_CLASS_TEXT);
    p.addView(f, new LinearLayout.LayoutParams(-1, -2));
    return f;
  }
  CheckBox check(
      LinearLayout p, String name, boolean value, java.util.function.Consumer<Boolean> change) {
    CheckBox b = new CheckBox(this);
    b.setText(name);
    b.setTextColor(TEXT);
    b.setMinHeight(dp(48));
    b.setChecked(value);
    p.addView(b);
    if (change != null)
      b.setOnCheckedChangeListener((v, on) -> change.accept(on));
    return b;
  }
  Spinner spinner(
      LinearLayout p, List<String> values, int selection, java.util.function.IntConsumer changed) {
    Spinner s = new Spinner(this);
    ArrayAdapter<String> a = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, values);
    a.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
    s.setAdapter(a);
    s.setSelection(Math.max(0, selection));
    p.addView(s, new LinearLayout.LayoutParams(-1, dp(52)));
    s.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
      boolean first = true;
      public void onItemSelected(AdapterView<?> v, View w, int pos, long id) {
        if (first) {
          first = false;
          return;
        }
        if (changed != null)
          changed.accept(pos);
      }
      public void onNothingSelected(AdapterView<?> v) {}
    });
    return s;
  }
  void slider(
      LinearLayout p, String name, int min, int max, int value, String suffix, IntAction action) {
    TextView t = text(p, name + ": " + value + suffix, 14, MUTED);
    SeekBar b = new SeekBar(this);
    b.setMax(max - min);
    b.setProgress(Store.clamp(value, min, max) - min);
    b.setContentDescription(name);
    p.addView(b, new LinearLayout.LayoutParams(-1, dp(48)));
    b.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
      public void onProgressChanged(SeekBar s, int n, boolean user) {
        t.setText(name + ": " + (n + min) + suffix);
      }
      public void onStartTrackingTouch(SeekBar s) {}
      public void onStopTrackingTouch(SeekBar s) {
        act(() -> action.run(s.getProgress() + min));
      }
    });
  }
  void build() {
    root = column();
    root.setBackgroundColor(BG);
    root.setPadding(dp(16), dp(10), dp(16), 0);
    root.setOnApplyWindowInsetsListener((v, i) -> {
      v.setPadding(
          dp(16), dp(10) + i.getSystemWindowInsetTop(), dp(16), i.getSystemWindowInsetBottom());
      return i;
    });
    LinearLayout top = row();
    root.addView(top);
    TextView name = text(top, "Lights", 30, TEXT);
    name.setTypeface(null, Typeface.BOLD);
    name.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
    Button refresh = button(top, "Refresh", () -> e.refresh(true));
    refresh.setLayoutParams(new LinearLayout.LayoutParams(dp(100), dp(48)));
    subtitle = text(root, "Govee + infrared", 12, MUTED);
    HorizontalScrollView nav = new HorizontalScrollView(this);
    nav.setHorizontalScrollBarEnabled(false);
    LinearLayout tabs = row();
    nav.addView(tabs);
    for (String n :
        new String[] {"Lights", "Infrared", "Routines", "Presence & audio", "Settings", "Log"}) {
      Button b = button(tabs, n, () -> {
        tab = n;
        render();
      });
      b.setLayoutParams(new LinearLayout.LayoutParams(dp(n.length() * 9 + 34), dp(48)));
    }
    root.addView(nav);
    scroll = new ScrollView(this);
    scroll.setFillViewport(true);
    content = column();
    content.setFocusableInTouchMode(true);
    content.setPadding(0, dp(8), 0, dp(20));
    scroll.addView(content);
    root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
    setContentView(root);
    render();
  }
  void render() {
    if (e == null)
      return;
    rememberScroll();
    if (scrollRestore != null)
      scroll.getViewTreeObserver().removeOnPreDrawListener(scrollRestore);
    content.removeAllViews();
    content.requestFocus();
    stateViews.clear();
    subtitle.setText(e.sync.status);
    switch (tab) {
      case "Infrared":
        infrared();
        break;
      case "Routines":
        routines();
        break;
      case "Presence & audio":
        automation();
        break;
      case "Settings":
        settings();
        break;
      case "Log":
        logs();
        break;
      default:
        lights();
    }
    renderedPage = tab
        + (tab.equals("Lights")          ? ":" + group
                : tab.equals("Infrared") ? ":" + hubId + ":" + remoteId
                                         : "");
    final int position = scrollPositions.getInt(renderedPage, 0);
    // Restore after layout, when ScrollView knows the new content height.
    scrollRestore = () -> {
      scroll.getViewTreeObserver().removeOnPreDrawListener(scrollRestore);
      scrollRestore = null;
      scroll.scrollTo(0, position);
      scrollPositions.putInt(renderedPage, scroll.getScrollY());
      return true;
    };
    scroll.getViewTreeObserver().addOnPreDrawListener(scrollRestore);
  }
  void rememberScroll() {
    // Consecutive updates before layout must retain the pending position.
    if (scroll != null && !renderedPage.isEmpty() && scrollRestore == null)
      scrollPositions.putInt(renderedPage, scroll.getScrollY());
  }
  @Override
  public void changed(String kind) {
    if (isFinishing())
      return;
    if (subtitle != null)
      subtitle.setText(e.sync.status);
    if (kind.equals("state")) {
      for (Runnable r : stateViews) r.run();
      return;
    }
    if (kind.equals("log")) {
      if (tab.equals("Log") && !dialogOpen)
        render();
      return;
    }
    if (kind.equals("sync"))
      return;
    if (kind.equals("error")) {
      if (!e.store.settings().optBoolean("hideMessageBoxes") && !e.logs().isEmpty())
        Toast.makeText(this, e.logs().get(0), Toast.LENGTH_LONG).show();
      return;
    }
    if (dialogOpen)
      return;
    if (kind.equals("all") || kind.equals("devices") && tab.equals("Lights")
        || kind.equals("routines") && tab.equals("Routines")
        || kind.equals("ir") && tab.equals("Infrared")
        || (kind.equals("audio") || kind.equals("automation") || kind.equals("presence"))
            && tab.equals("Presence & audio"))
      render();
  }
  void lights() {
    List<String> keys = new ArrayList<>();
    keys.add("__all__");
    keys.addAll(e.rooms());
    if (!keys.contains(group))
      group = "__all__";
    List<String> labels = new ArrayList<>(keys);
    labels.set(0, "All lights");
    spinner(content, labels, keys.indexOf(group), i -> {
      group = keys.get(i);
      render();
    });
    if (e.store.devices().length() == 0) {
      LinearLayout c = card("Connect your lights");
      text(c,
          "Pair with your desktop in Settings to copy the account securely, or enter your Govee "
              + "API key. New bulbs paired to that Govee account appear automatically in both "
              + "apps.",
          15, MUTED);
      button(c, "Open Settings", () -> {
        tab = "Settings";
        render();
      });
      return;
    }
    String selected = group;
    LinearLayout gc = card(selected.equals("__all__") ? "All lights" : selected);
    text(gc, e.targets(selected).size() + " bulbs · saved room settings", 13, MUTED);
    lightControls(gc, selected, null);
    LinearLayout flags = column();
    gc.addView(flags);
    check(flags, "Turn on when ping host is reachable", e.groupFlag("pingAutoOn", selected),
        v -> act(() -> e.groupFlag("pingAutoOn", selected, v)));
    check(flags, "Turn off when ping host is unreachable", e.groupFlag("pingAutoOff", selected),
        v -> act(() -> e.groupFlag("pingAutoOff", selected, v)));
    check(flags, "Audio-reactive brightness", e.groupFlag("audioReactive", selected),
        v -> act(() -> e.groupFlag("audioReactive", selected, v)));
    text(flags,
        "Presence and audio run when enabled in Presence & audio. The All lights switch also "
            + "applies to every room.",
        12, MUTED);
    List<JSONObject> ds = e.targets(selected);
    ds.sort(Comparator.comparing(d -> d.optString("deviceName"), String.CASE_INSENSITIVE_ORDER));
    for (JSONObject d : ds) {
      LinearLayout c = card(d.optString("deviceName", "Light"));
      text(c, d.optString("sku") + " · " + d.optString("device"), 11, MUTED);
      lightControls(c, d.optString("device"), d);
    }
  }
  void lightControls(LinearLayout c, String target, JSONObject device) {
    TextView state = text(c, "Reading status…", 14, ACCENT);
    Runnable update = () -> {
      if (device == null) {
        int on = 0, known = 0, pending = 0, failed = 0;
        for (JSONObject d : e.targets(target)) {
          String id = d.optString("device");
          if (!e.controls.status(id).isEmpty() || e.desired.containsKey(id))
            pending++;
          if (e.commandErrors.containsKey(id))
            failed++;
          if (e.state(d).has("powerSwitch")) {
            known++;
            if (e.isOn(d))
              on++;
          }
        }
        state.setText(on + " on · " + (known - on) + " off"
            + (known < e.targets(target).size() ? " · some states unknown" : "")
            + (pending > 0 ? "\n" + pending + " bulb(s) pending" : "")
            + (failed > 0 ? "\n" + failed + " bulb(s) need attention — see status below" : ""));
      } else {
        JSONObject s = e.state(device);
        String id = device.optString("device");
        Long time = e.stateTimes.get(id);
        String progress = e.controlStatus(id);
        state.setText((s.has("powerSwitch") ? (e.isOn(device) ? "On" : "Off") : "Unknown")
            + (s.has("brightness") ? " · " + s.optInt("brightness") + "%" : "")
            + (s.has("colorTemperatureK") ? " · " + s.optInt("colorTemperatureK") + " K" : "")
            + (!progress.isEmpty() ? "\n" + progress : "")
            + (time == null ? ""
                            : "\nGovee state at "
                        + new java.text.SimpleDateFormat("HH:mm:ss", Locale.getDefault())
                            .format(new Date(time))));
      }
    };
    stateViews.add(update);
    update.run();
    LinearLayout p = row();
    c.addView(p);
    button(p, "On", () -> e.control(target, "powerSwitch", 1, "MANUAL", true));
    button(p, "Off", () -> e.control(target, "powerSwitch", 0, "MANUAL", false));
    JSONObject initial = device == null ? e.profile(target) : e.state(device);
    if (device == null || Govee.supports(device, "brightness"))
      slider(c, "Brightness", 1, 100, initial.optInt("brightness", 100), "%", v -> {
        if (device == null)
          e.setProfile(target, "brightness", v);
        e.control(target, "brightness", v, "MANUAL", false);
      });
    if (device == null || Govee.supports(device, "colorTemperatureK"))
      slider(c, "White temperature", 2000, 9000,
          initial.optInt(device == null ? "temperature" : "colorTemperatureK", 4000), " K", v -> {
            if (device == null)
              e.setProfile(target, "temperature", v);
            e.control(target, "colorTemperatureK", v, "MANUAL", false);
          });
    if (device == null || Govee.supports(device, "colorRgb"))
      button(c, "Choose color", () -> {
        JSONObject current = device == null ? e.profile(target) : e.state(device);
        String color = device == null
            ? current.optString("color", "#ffffff")
            : String.format(Locale.ROOT, "#%06x", current.optInt("colorRgb", 0xffffff));
        pickColor(color, v -> {
          if (device == null)
            e.setProfile(target, "color", v);
          e.control(target, "colorRgb", Engine.color(v), "MANUAL", false);
        });
      });
  }
  AlertDialog pickColor(String initial, TextAction done) {
    ColorPickerView picker = new ColorPickerView(this, Engine.color(initial));
    ScrollView viewport = new ScrollView(this);
    viewport.addView(picker);
    AlertDialog d = new AlertDialog.Builder(this)
                        .setTitle("Choose color")
                        .setView(viewport)
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Apply", null)
                        .create();
    d.setOnShowListener(v -> d.getButton(-1).setOnClickListener(w -> act(() -> {
      done.run(String.format(Locale.ROOT, "#%06x", picker.selectedColor() & 0xffffff));
      d.dismiss();
    })));
    d.show();
    return d;
  }
  void colorSwatch(Button button, String color) {
    GradientDrawable swatch = bg(0xff000000 | Engine.color(color), 5);
    swatch.setStroke(dp(1), MUTED);
    swatch.setBounds(0, 0, dp(28), dp(24));
    button.setCompoundDrawablesRelative(swatch, null, null, null);
    button.setCompoundDrawablePadding(dp(10));
  }
  JSONObject selectedHub() {
    for (JSONObject h : Store.objects(Store.array(e.store.infrared(), "hubs")))
      if (h.optString("id").equals(hubId))
        return h;
    return null;
  }
  JSONObject selectedRemote() {
    for (JSONObject r : Store.objects(Store.array(e.store.infrared(), "remotes")))
      if (r.optString("id").equals(remoteId) && r.optString("hub").equals(hubId))
        return r;
    return null;
  }
  void infrared() {
    LinearLayout intro = card("Infrared remotes");
    text(intro,
        "Control your BroadLink Mini directly by IP on home Wi-Fi or WireGuard. Power is a toggle; "
            + "infrared cannot confirm appliance state.",
        14, MUTED);
    LinearLayout actions = row();
    intro.addView(actions);
    button(actions, "Discover", () -> e.startIr("Discovering local hubs…", () -> {
      android.net.wifi.WifiManager w =
          (android.net.wifi.WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
      android.net.wifi.WifiManager.MulticastLock lock = w.createMulticastLock("Lights discovery");
      lock.acquire();
      try {
        e.mergeHubs(Broadlink.discover(null));
      } finally {
        lock.release();
      }
    }));
    button(actions, "Add by IP",
        ()
            -> prompt("Add hub", "Hub IPv4 address", "",
                s -> e.startIr("Identifying hub…", () -> e.mergeHubs(Broadlink.discover(s)))));
    button(intro, "Check support",
        ()
            -> e.log("IR",
                "Native BroadLink RM Mini/RM4/Pro infrared support is ready. No Python is needed "
                    + "on Android."));
    List<JSONObject> hubs = Store.objects(Store.array(e.store.infrared(), "hubs"));
    if (hubs.isEmpty()) {
      text(intro,
          "Discover on home Wi-Fi, or add the Mini by IP. Broadcast discovery does not cross "
              + "WireGuard.",
          14, MUTED);
      return;
    }
    if (selectedHub() == null)
      hubId = hubs.get(0).optString("id");
    List<String> labels = new ArrayList<>();
    int index = 0;
    for (int i = 0; i < hubs.size(); i++) {
      JSONObject h = hubs.get(i);
      labels.add(h.optString("name") + " · " + h.optString("host"));
      if (h.optString("id").equals(hubId))
        index = i;
    }
    spinner(intro, labels, index, i -> {
      hubId = hubs.get(i).optString("id");
      remoteId = "";
      render();
    });
    JSONObject hub = selectedHub();
    text(
        intro, "Hub " + hub.optString("id") + " · lock state is checked before sending", 12, MUTED);
    LinearLayout ha = row();
    intro.addView(ha);
    button(ha, "Name room", () -> prompt("Room name", "Name", hub.optString("name"), s -> {
      JSONObject root = e.store.infrared();
      for (JSONObject h : Store.objects(Store.array(root, "hubs")))
        if (h.optString("id").equals(hubId))
          h.put("name", s);
      e.store.infrared(root);
      render();
    }));
    button(ha, "Remove hub", () -> confirm("Remove this hub and its saved remotes?", () -> {
      JSONObject root = e.store.infrared();
      JSONArray hs = new JSONArray(), rs = new JSONArray();
      for (JSONObject h : Store.objects(Store.array(root, "hubs")))
        if (!h.optString("id").equals(hubId))
          hs.put(h);
      for (JSONObject r : Store.objects(Store.array(root, "remotes")))
        if (!r.optString("hub").equals(hubId))
          rs.put(r);
      root.put("hubs", hs).put("remotes", rs);
      e.store.infrared(root);
      hubId = remoteId = "";
      render();
    }));
    LinearLayout remote = card("TV / projector");
    LinearLayout ra = row();
    remote.addView(ra);
    button(ra, "Add remote",
        () -> prompt("Add remote", "Remote name", "TV", s -> addRemote(s, false)));
    button(ra, "Add Acer projector", () -> addRemote("Acer H6510BD", true));
    List<JSONObject> remotes = new ArrayList<>();
    for (JSONObject r : Store.objects(Store.array(e.store.infrared(), "remotes")))
      if (r.optString("hub").equals(hubId))
        remotes.add(r);
    if (remotes.isEmpty())
      return;
    if (selectedRemote() == null)
      remoteId = remotes.get(0).optString("id");
    List<String> names = new ArrayList<>();
    int ri = 0;
    for (int i = 0; i < remotes.size(); i++) {
      names.add(remotes.get(i).optString("name"));
      if (remotes.get(i).optString("id").equals(remoteId))
        ri = i;
    }
    spinner(remote, names, ri, i -> {
      remoteId = remotes.get(i).optString("id");
      render();
    });
    JSONObject r = selectedRemote(), commands = r.optJSONObject("commands");
    List<String> buttons = new ArrayList<>();
    if (commands != null)
      for (Iterator<String> it = commands.keys(); it.hasNext();) buttons.add(it.next());
    List<String> preferred =
        Arrays.asList("Power", "Input", "HDMI", "Up", "Menu", "OK", "Left", "Down", "Right");
    buttons.sort(Comparator.comparingInt(n -> preferred.contains(n) ? preferred.indexOf(n) : 100));
    for (int i = 0; i < buttons.size(); i += 3) {
      LinearLayout line = row();
      remote.addView(line);
      for (int j = i; j < Math.min(i + 3, buttons.size()); j++) {
        String name = buttons.get(j);
        button(line, name.equals("Power") ? "Power toggle" : name, () -> sendIr(name))
            .setEnabled(!e.irBusy);
      }
    }
    button(remote, "Test Menu", () -> sendIr("Menu")).setEnabled(!e.irBusy);
    EditText cmd = input(remote, "Button to learn, send or forget", "Menu", false);
    LinearLayout ca = row();
    remote.addView(ca);
    button(ca, "Learn", () -> learn(cmd.getText().toString())).setEnabled(!e.irBusy);
    button(ca, "Send", () -> sendIr(cmd.getText().toString())).setEnabled(!e.irBusy);
    button(ca, "Forget", () -> confirm("Forget this saved button?", () -> {
      editCommand(cmd.getText().toString(), null);
      render();
    })).setEnabled(!e.irBusy);
    if (e.irBusy)
      button(remote, "Cancel operation", e::cancelIr);
    button(
        remote, "Remove remote", () -> confirm("Remove this remote and its saved buttons?", () -> {
          JSONObject all = e.store.infrared();
          JSONArray rs = new JSONArray();
          for (JSONObject x : Store.objects(Store.array(all, "remotes")))
            if (!x.optString("id").equals(remoteId))
              rs.put(x);
          all.put("remotes", rs);
          e.store.infrared(all);
          remoteId = "";
          render();
        }));
    text(remote,
        "Learning: point the original remote at the Mini and press the selected button once. If "
            + "locked, disable “Lock device” in the BroadLink app.",
        13, MUTED);
    if (!e.logs().isEmpty())
      text(remote, e.logs().get(0), 12, ACCENT);
  }
  void addRemote(String name, boolean acer) throws Exception {
    JSONObject all = e.store.infrared(), commands = new JSONObject();
    if (acer)
      commands = new JSONObject(Store.readText(getAssets().open("acer-h6510bd.json")))
                     .getJSONObject("commands");
    JSONObject r = Store.obj(
        "id", UUID.randomUUID().toString(), "hub", hubId, "name", name, "commands", commands);
    if (acer)
      r.put("preset", "acer-h6510bd");
    JSONArray rs = Store.array(all, "remotes");
    rs.put(r);
    all.put("remotes", rs);
    e.store.infrared(all);
    remoteId = r.getString("id");
    render();
  }
  void editCommand(String command, String code) throws Exception {
    String name = command.trim();
    if (name.isEmpty() || name.length() > 80)
      throw new IOException("Enter a button name (1–80 characters).");
    JSONObject all = e.store.infrared();
    for (JSONObject r : Store.objects(Store.array(all, "remotes")))
      if (r.optString("id").equals(remoteId)) {
        JSONObject c = r.getJSONObject("commands");
        if (code == null)
          c.remove(name);
        else
          c.put(name, code);
      }
    e.store.infrared(all);
  }
  void sendIr(String name) throws Exception {
    JSONObject h = selectedHub(), r = selectedRemote();
    if (h == null || r == null)
      throw new IOException("Choose a hub and remote.");
    String code = r.getJSONObject("commands").optString(name.trim());
    Broadlink.code(code);
    String host = h.getString("host"), id = h.getString("id");
    e.startIr("Sending " + name + " to " + r.optString("name") + "…", () -> {
      Broadlink.connect(host, id).send(code);
      e.log("IR", "Sent " + name + ". Check the appliance for its response.");
    });
  }
  void learn(String command) throws Exception {
    String name = command.trim();
    if (name.isEmpty() || name.length() > 80)
      throw new IOException("Enter a button name.");
    JSONObject h = selectedHub(), r = selectedRemote();
    String rid = r.getString("id"), hid = h.getString("id");
    e.startIr("Preparing to learn " + name + "…", () -> {
      String code = Broadlink.connect(h.getString("host"), hid)
                        .learn(()
                                   -> e.log("IR",
                                       "Point the remote at the Mini and press " + name
                                           + " once (30 seconds)."));
      if (Thread.currentThread().isInterrupted())
        throw new InterruptedException();
      JSONObject all = e.store.infrared();
      boolean found = false;
      for (JSONObject x : Store.objects(Store.array(all, "remotes")))
        if (x.optString("id").equals(rid) && x.optString("hub").equals(hid)) {
          x.getJSONObject("commands").put(name, code);
          found = true;
        }
      if (found) {
        e.store.infrared(all);
        e.log("IR", "Saved " + name + ".");
      }
    });
  }
  void routines() {
    LinearLayout c = card("Daily routines");
    text(c,
        e.sync.phoneOwnsSchedules()
            ? "Schedules run on this phone when background automation is enabled."
            : "Schedules run on the desktop. Edits sync both ways.",
        14, MUTED);
    button(c, "Add routine", () -> editRoutine(null));
    for (JSONObject r : Store.objects(Store.array(e.store.routines(), "routines"))) {
      LinearLayout rc = card(r.optString("name"));
      text(rc,
          r.optString("time") + " · " + daysLabel(Store.array(r, "days")) + " · "
              + new String[] {"Any presence", "Host reachable",
                  "Host unreachable"}[Store.clamp(r.optInt("phoneCondition"), 0, 2)],
          13, MUTED);
      check(rc, "Enabled", r.optBoolean("enabled", true), v -> act(() -> {
        JSONObject all = e.store.routines();
        for (JSONObject x : Store.objects(Store.array(all, "routines")))
          if (x.optString("id").equals(r.optString("id")))
            x.put("enabled", v);
        e.saveRoutines(all);
      }));
      for (JSONObject a : Store.objects(Store.array(r, "settings")))
        text(rc, actionLabel(a), 13, TEXT);
      LinearLayout buttons = row();
      rc.addView(buttons);
      button(buttons, "Edit", () -> editRoutine(r));
      button(buttons, "Run now", () -> e.runRoutine(r));
      button(buttons, "Delete", () -> confirm("Delete this routine on both paired apps?", () -> {
        JSONObject all = e.store.routines();
        JSONArray rs = new JSONArray();
        for (JSONObject x : Store.objects(Store.array(all, "routines")))
          if (!x.optString("id").equals(r.optString("id")))
            rs.put(x);
        all.put("routines", rs);
        e.saveRoutines(all);
        render();
      }));
    }
  }
  static String daysLabel(JSONArray a) {
    String[] d = {"", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"};
    List<String> out = new ArrayList<>();
    for (int i = 0; i < a.length(); i++) {
      int n = a.optInt(i);
      if (n >= 1 && n <= 7)
        out.add(d[n]);
    }
    return String.join(", ", out);
  }
  static String actionLabel(JSONObject a) {
    String g = a.optString("group", "__all__");
    List<String> p = new ArrayList<>();
    p.add(g.equals("__all__") ? "All lights" : g);
    if (a.optBoolean("usePower"))
      p.add(a.optInt("power", 1) == 0 ? "off" : "on");
    if (a.optBoolean("useBrightness"))
      p.add(a.optInt("brightness", 100) + "%");
    if (a.optBoolean("useColor"))
      p.add("custom color");
    else if (a.optBoolean("useTemp"))
      p.add(a.optInt("temperature", 4000) + " K");
    return String.join(" · ", p);
  }
  class ActionEditor {
    LinearLayout box;
    Spinner groups, power;
    CheckBox useBrightness, useTemp, useColor;
    EditText brightness, temp;
    Button color;
    String selectedColor;
    List<String> keys;
    JSONObject value() throws Exception {
      return Store.obj("group", keys.get(groups.getSelectedItemPosition()), "usePower",
          power.getSelectedItemPosition() != 0, "power",
          power.getSelectedItemPosition() == 2 ? 0 : 1, "useBrightness", useBrightness.isChecked(),
          "brightness", number(brightness, 1, 100), "useTemp", useTemp.isChecked(), "temperature",
          number(temp, 2000, 9000), "useColor", useColor.isChecked(), "color", selectedColor);
    }
  }
  ActionEditor actionEditor(LinearLayout parent, JSONObject a, List<ActionEditor> rows) {
    ActionEditor r = new ActionEditor();
    r.box = card(parent, "Group action");
    r.keys = new ArrayList<>();
    r.keys.add("__all__");
    r.keys.addAll(e.rooms());
    String selected = a.optString("group", "__all__");
    if (!r.keys.contains(selected))
      r.keys.add(selected);
    List<String> labels = new ArrayList<>(r.keys);
    labels.set(0, "All lights");
    r.groups = spinner(r.box, labels, r.keys.indexOf(selected), null);
    r.power = spinner(r.box, Arrays.asList("Keep power unchanged", "Turn on", "Turn off"),
        !a.optBoolean("usePower")       ? 0
            : a.optInt("power", 1) == 0 ? 2
                                        : 1,
        null);
    r.useBrightness = check(r.box, "Set brightness", a.optBoolean("useBrightness"), null);
    r.brightness =
        input(r.box, "Brightness (1–100%)", String.valueOf(a.optInt("brightness", 100)), true);
    r.useTemp = check(r.box, "Set white temperature", a.optBoolean("useTemp"), null);
    r.temp = input(
        r.box, "Temperature (2000–9000 K)", String.valueOf(a.optInt("temperature", 4000)), true);
    r.useColor =
        check(r.box, "Set color (takes precedence over white)", a.optBoolean("useColor"), null);
    r.selectedColor = a.optString("color", "#ffffff");
    r.color = button(r.box, "Choose color", () -> pickColor(r.selectedColor, s -> {
      r.selectedColor = s;
      colorSwatch(r.color, s);
    }));
    colorSwatch(r.color, r.selectedColor);
    button(r.box, "Remove action", () -> {
      parent.removeView(r.box);
      rows.remove(r);
    });
    rows.add(r);
    return r;
  }
  void editRoutine(JSONObject original) throws Exception {
    JSONObject baselineAtOpen = e.store.routines();
    JSONObject r = original == null
        ? Store.obj("id", UUID.randomUUID().toString(), "name", "Schedule", "time", "08:00",
              "enabled", true, "phoneCondition", 0, "days",
              new JSONArray(Arrays.asList(1, 2, 3, 4, 5, 6, 7)), "settings", new JSONArray())
        : Store.copy(original);
    ScrollView sv = new ScrollView(this);
    LinearLayout l = column();
    l.setPadding(dp(16), dp(4), dp(16), dp(16));
    sv.addView(l);
    EditText name = input(l, "Name", r.optString("name"), false);
    CheckBox enabled = check(l, "Enabled", r.optBoolean("enabled", true), null);
    Button time = button(l, "Time · " + r.optString("time"), () -> {});
    String[] timeValue = {r.optString("time")};
    time.setOnClickListener(v -> {
      String[] parts = timeValue[0].split(":");
      new TimePickerDialog(this, (picker, h, m) -> {
        timeValue[0] = String.format(Locale.ROOT, "%02d:%02d", h, m);
        time.setText("Time · " + timeValue[0]);
      }, Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), true).show();
    });
    Spinner condition = spinner(l,
        Arrays.asList(
            "Any presence", "Only if ping host is reachable", "Only if ping host is unreachable"),
        r.optInt("phoneCondition"), null);
    text(l, "Days", 14, MUTED);
    CheckBox[] days = new CheckBox[7];
    JSONArray selected = Store.array(r, "days");
    String[] names = {"Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"};
    for (int line = 0; line < 2; line++) {
      LinearLayout row = row();
      l.addView(row);
      for (int j = line * 4; j < Math.min(line * 4 + 4, 7); j++) {
        boolean on = false;
        for (int z = 0; z < selected.length(); z++)
          if (selected.optInt(z) == j + 1)
            on = true;
        days[j] = check(row, names[j], on, null);
        days[j].setLayoutParams(new LinearLayout.LayoutParams(0, dp(48), 1));
        days[j].setTextSize(12);
      }
    }
    LinearLayout actions = column();
    l.addView(actions);
    List<ActionEditor> rows = new ArrayList<>();
    for (JSONObject a : Store.objects(Store.array(r, "settings"))) actionEditor(actions, a, rows);
    if (rows.isEmpty())
      actionEditor(actions, new JSONObject(), rows);
    button(l, "Add group action", () -> actionEditor(actions, new JSONObject(), rows));
    AlertDialog d = new AlertDialog.Builder(this)
                        .setTitle(original == null ? "Add routine" : "Edit routine")
                        .setView(sv)
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Save", null)
                        .create();
    dialogOpen = true;
    d.setOnDismissListener(x -> {
      dialogOpen = false;
      render();
    });
    d.setOnShowListener(x -> d.getButton(-1).setOnClickListener(v -> act(() -> {
      JSONArray ds = new JSONArray(), as = new JSONArray();
      for (int i = 0; i < 7; i++)
        if (days[i].isChecked())
          ds.put(i + 1);
      for (ActionEditor a : rows) as.put(a.value());
      r.put("name", name.getText().toString().trim())
          .put("enabled", enabled.isChecked())
          .put("time", timeValue[0])
          .put("phoneCondition", condition.getSelectedItemPosition())
          .put("days", ds)
          .put("settings", as);
      JSONObject all = Store.copy(baselineAtOpen);
      JSONArray rs = new JSONArray();
      boolean found = false;
      for (JSONObject existing : Store.objects(Store.array(all, "routines"))) {
        if (existing.optString("id").equals(r.optString("id"))) {
          rs.put(r);
          found = true;
        } else
          rs.put(existing);
      }
      if (!found)
        rs.put(r);
      all.put("routines", rs);
      e.saveRoutines(SyncClient.merge(baselineAtOpen, all, e.store.routines()));
      d.dismiss();
    })));
    d.show();
    d.getWindow().setLayout(-1, (int) (getResources().getDisplayMetrics().heightPixels * .9));
  }
  int number(EditText f, int min, int max) throws IOException {
    try {
      int v = Integer.parseInt(f.getText().toString());
      if (v < min || v > max)
        throw new NumberFormatException();
      return v;
    } catch (Exception ex) {
      throw new IOException("Enter a number from " + min + " to " + max + ".");
    }
  }
  void automation() {
    JSONObject c = e.store.settings();
    LinearLayout run = card("Background automation");
    text(run, e.automating ? "Running on this phone" : "Stopped on this phone", 16, ACCENT);
    text(run,
        "Keeps routines, presence checks and sync active with an ongoing notification. Allow "
            + "unrestricted battery use if your phone stops background tasks.",
        14, MUTED);
    button(run, e.automating ? "Stop automation" : "Start automation", () -> {
      if (e.automating) {
        e.store.putSetting("automationEnabled", false);
        stopService(new Intent(this, AutomationService.class));
      } else {
        e.store.putSetting("automationEnabled", true);
        notificationPermission();
        startForegroundService(new Intent(this, AutomationService.class).setAction("start"));
      }
    });
    check(run, "Resume automation after phone restarts", c.optBoolean("resumeAfterBoot"),
        v -> act(() -> e.store.putSetting("resumeAfterBoot", v)));
    button(run, "Open Android battery settings",
        ()
            -> startActivity(
                new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + getPackageName()))));
    if (!e.store.sync().optString("host").isEmpty()) {
      LinearLayout owner = card("Run shared schedules on");
      text(owner,
          "One app executes scheduled routines to avoid duplicate commands. Both apps can edit and "
              + "run routines manually.",
          14, MUTED);
      List<String> opts = Arrays.asList("Desktop (recommended)", "This phone");
      spinner(owner, opts, e.sync.phoneOwnsSchedules() ? 1 : 0,
          i -> e.sync.owner(i == 0 ? "desktop" : "phone"));
    }
    LinearLayout presence = card("Presence");
    text(presence, "Ping host: " + c.optString("phoneHost", "192.168.42.2"), 14, TEXT);
    text(presence,
        e.presence == null ? "Not checked yet"
            : e.presence   ? "Reachable"
                           : "Unreachable",
        16, ACCENT);
    text(presence,
        "Room and All lights presence switches are under Lights. With WireGuard, a reachable phone "
            + "means connected to the tunnel; it does not necessarily mean physically at home.",
        13, MUTED);
    LinearLayout audio = card("Audio-reactive lighting");
    text(audio, e.audioStatus, 16, ACCENT);
    text(audio,
        "Keeps each room's color and temperature, and varies brightness with audio. Enable "
            + "Audio-reactive brightness for the rooms you want under Lights.",
        14, MUTED);
    button(audio, "Use microphone", () -> requestAudio("microphone"));
    if (Build.VERSION.SDK_INT >= 29)
      button(audio, "Use this phone's playback", () -> requestAudio("playback"));
    button(audio, "Stop audio", () -> {
      if (e.automating)
        startForegroundService(new Intent(this, AutomationService.class).setAction("stopAudio"));
    });
    text(audio,
        "Playback capture requires Android's consent and works only with apps that permit audio "
            + "capture. Microphone mode is available for room audio. Desktop PulseAudio capture "
            + "remains available in the desktop app.",
        13, MUTED);
  }
  void notificationPermission() {
    if (Build.VERSION.SDK_INT >= 33
        && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED)
      requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS}, 80);
  }
  void requestAudio(String mode) {
    pendingAudio = mode;
    if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)
        != PackageManager.PERMISSION_GRANTED) {
      requestPermissions(new String[] {Manifest.permission.RECORD_AUDIO}, 81);
      return;
    }
    startAudio(mode);
  }
  void startAudio(String mode) {
    notificationPermission();
    if (mode.equals("playback") && Build.VERSION.SDK_INT >= 29) {
      startActivityForResult(
          getSystemService(MediaProjectionManager.class).createScreenCaptureIntent(), 82);
    } else
      startForegroundService(new Intent(this, AutomationService.class).setAction("microphone"));
  }
  @Override
  public void onRequestPermissionsResult(int req, String[] perms, int[] results) {
    super.onRequestPermissionsResult(req, perms, results);
    if (req == 81) {
      if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED)
        startAudio(pendingAudio);
      else
        e.log("AUDIO", "Microphone permission was not granted.");
    }
  }
  void settings() {
    LinearLayout sync = card("Desktop sync");
    text(sync, e.sync.status, 15, ACCENT);
    text(sync,
        "Pair once with Lights → Phone sync on your desktop. The same connection works on your "
            + "home LAN and through WireGuard. Routines sync in both directions; bulb changes "
            + "trigger "
            + "a refresh in the other app.",
        14, MUTED);
    button(sync, "Pair with desktop",
        ()
            -> prompt("Pair with desktop",
                "Paste the pairing code from desktop Lights → Phone sync", "", e.sync::pair));
    if (!e.store.sync().optString("host").isEmpty()) {
      text(sync, "Desktop: " + e.store.sync().optString("host"), 13, MUTED);
      button(sync, "Sync now", e.sync::poll);
      button(
          sync, "Forget pairing", () -> confirm("Disconnect this phone from desktop sync?", () -> {
            e.store.sync(new JSONObject());
            e.store.credential("sync", "");
            e.sync.status = "Not paired";
            render();
          }));
    }
    LinearLayout account = card("Govee account");
    boolean hasKey = false;
    try {
      hasKey = !e.store.credential("govee").isEmpty();
    } catch (Exception ignored) {
    }
    text(account,
        hasKey ? "API key is saved securely on this phone."
               : "Pair to copy your API key securely, or enter it here.",
        14, MUTED);
    button(account, "Change API key", () -> keyDialog());
    button(account, "Refresh devices and status", () -> e.refresh(true));
    text(account,
        "New bulbs are paired using Govee first. Both Lights apps automatically refresh the "
            + "account's device list.",
        13, MUTED);
    JSONObject c = e.store.settings();
    LinearLayout cfg = card("Presence and audio settings");
    EditText host = input(cfg, "Ping host / IP", c.optString("phoneHost", "192.168.42.2"), false);
    EditText interval = input(
        cfg, "Audio interval (1–5000 ms)", "" + c.optInt("audioReactiveIntervalMs", 100), true);
    EditText device = input(cfg, "Per-bulb minimum gap (100–60000 ms)",
        "" + c.optInt("audioReactivePerDeviceMinMs", 7000), true);
    EditText global = input(cfg, "Global minimum gap (10–10000 ms)",
        "" + c.optInt("audioReactiveGlobalMinMs", 500), true);
    EditText max = input(cfg, "Maximum commands per tick (1–20)",
        "" + c.optInt("audioReactiveMaxCommandsPerTick", 1), true);
    EditText dead = input(cfg, "Brightness deadband (1–25)",
        "" + c.optInt("audioReactiveBrightnessDeadband", 2), true);
    CheckBox hide = check(
        cfg, "Hide notification messages inside the app", c.optBoolean("hideMessageBoxes"), null);
    text(cfg,
        "Use at least 6000 ms between audio commands per bulb to reduce cloud rate-limit errors.",
        13, MUTED);
    button(cfg, "Save settings", () -> {
      String h = host.getText().toString().trim();
      if (!h.matches("[a-zA-Z0-9._:-]{1,253}") || h.startsWith("-"))
        throw new IOException("Enter a valid ping host.");
      JSONObject s = e.store.settings();
      s.put("phoneHost", h)
          .put("audioReactiveIntervalMs", number(interval, 1, 5000))
          .put("audioReactivePerDeviceMinMs", number(device, 100, 60000))
          .put("audioReactiveGlobalMinMs", number(global, 10, 10000))
          .put("audioReactiveMaxCommandsPerTick", number(max, 1, 20))
          .put("audioReactiveBrightnessDeadband", number(dead, 1, 25))
          .put("hideMessageBoxes", hide.isChecked());
      e.store.settings(s);
      e.log("SETTINGS", "Saved.");
    });
    LinearLayout files = card("Import / export");
    text(files,
        "Import desktop Lights.json, routines.json, infrared.json, or a phone backup. Exports "
            + "exclude API keys and pairing credentials.",
        13, MUTED);
    button(files, "Import settings file", () -> {
      Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                     .setType("*/*")
                     .addCategory(Intent.CATEGORY_OPENABLE);
      startActivityForResult(i, 83);
    });
    button(files, "Export settings and remotes", () -> {
      exportText = Store
                       .obj("settings", e.store.settings(), "routines", e.store.routines(),
                           "infrared", e.store.infrared())
                       .toString(2);
      startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT)
                                 .setType("application/json")
                                 .addCategory(Intent.CATEGORY_OPENABLE)
                                 .putExtra(Intent.EXTRA_TITLE, "Lights-backup.json"),
          84);
    });
    text(content, "Lights for Android 1.0.2 · Native Govee + BroadLink controls", 12, MUTED);
  }
  void keyDialog() {
    LinearLayout l = column();
    l.setPadding(dp(20), 0, dp(20), dp(10));
    EditText key = input(l, "Govee API key", "", false);
    key.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
    new AlertDialog.Builder(this)
        .setTitle("Govee API key")
        .setView(l)
        .setNegativeButton("Cancel", null)
        .setPositiveButton("Save", (d, w) -> act(() -> {
          String k = key.getText().toString().trim();
          if (k.isEmpty())
            throw new IOException("API key cannot be blank.");
          e.store.credential("govee", k);
          key.setText("");
          e.refresh(true);
          render();
        }))
        .show();
  }
  void logs() {
    LinearLayout c = card("Diagnostics");
    text(c,
        e.controls.size() + " controls pending · " + e.desired.size()
            + " bulbs awaiting confirmation · " + e.logs().size() + " / 500 recent events",
        13, MUTED);
    button(c, "Clear log", () -> {
      synchronized (e.log) {
        e.log.clear();
      }
      render();
    });
    TextView entries = text(c, String.join("\n\n", e.logs()), 12, TEXT);
    entries.setTextIsSelectable(true);
  }
  void prompt(String title, String label, String value, TextAction action) {
    LinearLayout l = column();
    l.setPadding(dp(20), 0, dp(20), dp(12));
    EditText f = input(l, label, value, false);
    if (title.equals("Pair with desktop")) {
      f.setSingleLine(false);
      f.setMinLines(3);
      f.setMaxLines(5);
      f.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
          | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
    }
    AlertDialog d = new AlertDialog.Builder(this)
                        .setTitle(title)
                        .setView(l)
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Save", null)
                        .create();
    d.setOnShowListener(v -> d.getButton(-1).setOnClickListener(w -> act(() -> {
      String s = f.getText().toString().trim();
      if (s.isEmpty())
        throw new IOException("Enter a value.");
      action.run(s);
      d.dismiss();
    })));
    d.show();
  }
  void confirm(String message, Action action) {
    new AlertDialog.Builder(this)
        .setMessage(message)
        .setNegativeButton("Cancel", null)
        .setPositiveButton("Confirm", (d, w) -> act(action))
        .show();
  }
  @Override
  protected void onActivityResult(int req, int result, Intent data) {
    super.onActivityResult(req, result, data);
    if (result != RESULT_OK || data == null)
      return;
    act(() -> {
      if (req == 82) {
        startForegroundService(new Intent(this, AutomationService.class)
                .setAction("playback")
                .putExtra("projection", data));
      } else if (req == 83) {
        JSONObject o =
            new JSONObject(Store.readText(getContentResolver().openInputStream(data.getData())));
        confirm("Import these settings? Matching local settings will be replaced; routine changes "
                + "sync to the desktop.",
            () -> {
              if (o.has("settings") && o.optJSONObject("settings") != null && o.has("infrared")) {
                Store.validateInfrared(o.getJSONObject("infrared"));
                Store.validateRoutines(o.getJSONObject("routines"));
                importSettings(o.getJSONObject("settings"));
                e.store.infrared(o.getJSONObject("infrared"));
                e.saveRoutines(o.getJSONObject("routines"));
              } else if (o.has("hubs")) {
                e.store.infrared(o);
              } else if (o.optJSONArray("routines") != null) {
                for (JSONObject r : Store.objects(o.getJSONArray("routines")))
                  if (!r.has("id"))
                    r.put("id", UUID.randomUUID().toString());
                e.saveRoutines(o);
              } else if (o.has("phoneHost") || o.has("apiKey") || o.has("tabSettings")) {
                importSettings(o);
              } else
                throw new IOException("Not a Lights settings file.");
              e.log("IMPORT", "Settings imported.");
              render();
              e.refresh(true);
            });
      } else if (req == 84) {
        try (OutputStream out = getContentResolver().openOutputStream(data.getData(), "wt")) {
          out.write(exportText.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        exportText = "";
        e.log("EXPORT", "Saved settings backup without credentials.");
      }
    });
  }
  void importSettings(JSONObject s) throws Exception {
    String key = s.optString("apiKey", "").trim();
    if (!key.isEmpty())
      e.store.credential("govee", key);
    s.remove("apiKey");
    e.store.settings(s);
  }
}
