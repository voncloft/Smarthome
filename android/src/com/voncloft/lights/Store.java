package com.voncloft.lights;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;
import org.json.*;

final class Store {
  final Context context;
  private JSONObject settings, infrared, routines, devices, sync;
  Store(Context c) throws Exception {
    context = c.getApplicationContext();
    settings = read("settings", obj("version", 2, "phoneHost", "192.168.42.2"));
    infrared =
        read("infrared", obj("version", 1, "hubs", new JSONArray(), "remotes", new JSONArray()));
    routines = read("routines", obj("version", 1, "routines", new JSONArray()));
    devices = read("devices", obj("devices", new JSONArray()));
    sync = read("sync", new JSONObject());
    boolean changed = false;
    for (JSONObject r : objects(routines.optJSONArray("routines")))
      if (!r.has("id")) {
        r.put("id", UUID.randomUUID().toString());
        changed = true;
      }
    if (changed)
      write("routines", routines);
  }
  static JSONObject obj(Object... values) {
    JSONObject o = new JSONObject();
    try {
      for (int i = 0; i < values.length; i += 2) o.put((String) values[i], values[i + 1]);
    } catch (JSONException e) {
      throw new IllegalArgumentException(e);
    }
    return o;
  }
  static JSONObject copy(JSONObject o) {
    try {
      return new JSONObject(o.toString());
    } catch (Exception e) {
      throw new IllegalArgumentException(e);
    }
  }
  static JSONArray array(JSONObject o, String k) {
    JSONArray a = o.optJSONArray(k);
    return a == null ? new JSONArray() : a;
  }
  static List<JSONObject> objects(JSONArray a) {
    List<JSONObject> l = new ArrayList<>();
    if (a != null)
      for (int i = 0; i < a.length(); i++) {
        JSONObject o = a.optJSONObject(i);
        if (o != null)
          l.add(o);
      }
    return l;
  }
  static String readText(InputStream s) throws IOException {
    try (InputStream in = s; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
      byte[] b = new byte[8192];
      int n;
      while ((n = in.read(b)) != -1) {
        if (out.size() + n > 2 * 1024 * 1024)
          throw new IOException("File is too large (maximum 2 MB).");
        out.write(b, 0, n);
      }
      return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }
  }
  private JSONObject read(String name, JSONObject fallback) throws Exception {
    File f = new File(context.getFilesDir(), name + ".json");
    if (f.exists())
      return new JSONObject(readText(new AtomicFile(f).openRead()));
    try {
      return new JSONObject(readText(context.getAssets().open("initial-" + name + ".json")));
    } catch (FileNotFoundException e) {
      return fallback;
    }
  }
  private void write(String name, JSONObject o) throws Exception {
    AtomicFile f = new AtomicFile(new File(context.getFilesDir(), name + ".json"));
    FileOutputStream s = f.startWrite();
    try {
      s.write(o.toString(2).getBytes(StandardCharsets.UTF_8));
      f.finishWrite(s);
    } catch (Exception e) {
      f.failWrite(s);
      throw e;
    }
  }
  synchronized JSONObject settings() {
    return copy(settings);
  }
  synchronized JSONObject infrared() {
    return copy(infrared);
  }
  synchronized JSONObject routines() {
    return copy(routines);
  }
  synchronized JSONObject sync() {
    return copy(sync);
  }
  synchronized JSONArray devices() {
    return array(copy(devices), "devices");
  }
  synchronized void settings(JSONObject o) throws Exception {
    o = copy(o);
    o.remove("apiKey");
    write("settings", o);
    settings = o;
  }
  synchronized void infrared(JSONObject o) throws Exception {
    validateInfrared(o);
    write("infrared", o);
    infrared = copy(o);
  }
  synchronized void routines(JSONObject o) throws Exception {
    validateRoutines(o);
    write("routines", o);
    routines = copy(o);
  }
  synchronized void devices(JSONArray a) throws Exception {
    devices = obj("devices", a);
    write("devices", devices);
  }
  synchronized void sync(JSONObject o) throws Exception {
    write("sync", o);
    sync = copy(o);
  }
  synchronized void putSetting(String k, Object v) throws Exception {
    JSONObject c = settings();
    c.put(k, v);
    settings(c);
  }
  static int clamp(int v, int lo, int hi) {
    return Math.max(lo, Math.min(v, hi));
  }
  static String room(JSONObject d) {
    String n = d.optString("deviceName", "Light").trim();
    return n.isEmpty() ? "Other" : n.split("\\s+")[0];
  }
  static void validateRoutines(JSONObject root) throws Exception {
    if (root.optJSONArray("routines") == null)
      throw new IOException("Missing routines list.");
    Set<String> ids = new HashSet<>();
    for (JSONObject r : objects(root.getJSONArray("routines"))) {
      if (!r.optString("time").matches("(?:[01][0-9]|2[0-3]):[0-5][0-9]"))
        throw new IOException("Routine time must be HH:mm.");
      if (r.optString("name").trim().isEmpty())
        throw new IOException("Routine name is required.");
      if (!r.has("id"))
        r.put("id", UUID.randomUUID().toString());
      if (!ids.add(r.getString("id")))
        throw new IOException("Duplicate routine IDs.");
      JSONArray days = array(r, "days");
      if (days.length() == 0)
        throw new IOException("Choose at least one day.");
      for (int i = 0; i < days.length(); i++)
        if (days.getInt(i) < 1 || days.getInt(i) > 7)
          throw new IOException("Invalid routine day.");
      if (array(r, "settings").length() == 0)
        throw new IOException("Add a group action.");
      for (JSONObject a : objects(array(r, "settings"))) {
        if (a.optString("group").isEmpty())
          throw new IOException("Choose a group.");
        if (!a.optString("color", "#ffffff").matches("#[0-9a-fA-F]{6}"))
          throw new IOException("Invalid color.");
      }
    }
  }
  static void validateInfrared(JSONObject root) throws Exception {
    if (root.optInt("version") != 1 || root.optJSONArray("hubs") == null
        || root.optJSONArray("remotes") == null)
      throw new IOException("Invalid infrared settings.");
    Set<String> hubs = new HashSet<>(), remotes = new HashSet<>();
    for (JSONObject h : objects(root.getJSONArray("hubs"))) {
      if (!h.optString("id").matches("[0-9a-f]{12}") || !hubs.add(h.getString("id")))
        throw new IOException("Invalid hub identity.");
      Broadlink.address(h.getString("host"));
      if (h.optString("name").trim().isEmpty())
        throw new IOException("Hub name is required.");
    }
    for (JSONObject r : objects(root.getJSONArray("remotes"))) {
      if (r.optString("id").isEmpty() || !remotes.add(r.getString("id"))
          || !hubs.contains(r.optString("hub")))
        throw new IOException("Invalid remote or hub reference.");
      if (r.optString("name").trim().isEmpty() || r.optJSONObject("commands") == null)
        throw new IOException("Invalid remote.");
      JSONObject c = r.getJSONObject("commands");
      for (Iterator<String> it = c.keys(); it.hasNext();) {
        String k = it.next();
        if (k.trim().isEmpty())
          throw new IOException("Button name is required.");
        Broadlink.code(c.getString(k));
      }
    }
  }
  private SecretKey secret() throws Exception {
    KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
    ks.load(null);
    String alias = "lights-private-settings";
    if (!ks.containsAlias(alias)) {
      KeyGenerator g = KeyGenerator.getInstance("AES", "AndroidKeyStore");
      g.init(new KeyGenParameterSpec
              .Builder(alias, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
              .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
              .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
              .build());
      g.generateKey();
    }
    return (SecretKey) ks.getKey(alias, null);
  }
  synchronized void credential(String name, String value) throws Exception {
    Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
    c.init(Cipher.ENCRYPT_MODE, secret());
    String encoded = Base64.getEncoder().encodeToString(c.getIV()) + ":"
        + Base64.getEncoder().encodeToString(c.doFinal(value.getBytes(StandardCharsets.UTF_8)));
    if (!context.getSharedPreferences("credentials", 0).edit().putString(name, encoded).commit())
      throw new IOException("Could not save credential.");
  }
  synchronized String credential(String name) throws Exception {
    String s = context.getSharedPreferences("credentials", 0).getString(name, "");
    if (s.isEmpty())
      return "";
    String[] parts = s.split(":");
    Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
    c.init(Cipher.DECRYPT_MODE, secret(),
        new GCMParameterSpec(128, Base64.getDecoder().decode(parts[0])));
    return new String(c.doFinal(Base64.getDecoder().decode(parts[1])), StandardCharsets.UTF_8);
  }
}
