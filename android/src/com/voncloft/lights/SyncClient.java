package com.voncloft.lights;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.cert.X509Certificate;
import java.util.*;
import java.util.concurrent.*;
import javax.net.ssl.*;
import org.json.*;

final class SyncClient {
  final Engine e;
  final ExecutorService worker = Executors.newSingleThreadExecutor();
  volatile boolean busy = false;
  volatile String status = "Not paired";
  long lastError = 0, sequence = -1;
  String serverInstance = "";
  SyncClient(Engine engine) {
    e = engine;
  }
  JSONObject request(String path, JSONObject body) throws Exception {
    JSONObject cfg = e.store.sync();
    String host = cfg.optString("host");
    Broadlink.address(host);
    int port = cfg.optInt("port", 43829);
    String pin = cfg.optString("fingerprint");
    if (!pin.matches("[0-9a-f]{64}"))
      throw new IOException("Invalid desktop certificate fingerprint. Pair again.");
    X509TrustManager tm = new X509TrustManager() {
      public X509Certificate[] getAcceptedIssuers() {
        return new X509Certificate[0];
      }
      public void checkClientTrusted(X509Certificate[] c, String a)
          throws java.security.cert.CertificateException {
        throw new java.security.cert.CertificateException("Not supported");
      }
      public void checkServerTrusted(X509Certificate[] c, String a)
          throws java.security.cert.CertificateException {
        try {
          if (c.length == 0
              || !MessageDigest.isEqual(pin.getBytes(StandardCharsets.US_ASCII),
                  Broadlink.hex(MessageDigest.getInstance("SHA-256").digest(c[0].getEncoded()))
                      .getBytes(StandardCharsets.US_ASCII)))
            throw new java.security.cert.CertificateException(
                "Desktop certificate changed. Pair again.");
        } catch (GeneralSecurityException ex) {
          throw new java.security.cert.CertificateException(ex);
        }
      }
    };
    SSLContext tls = SSLContext.getInstance("TLS");
    tls.init(null, new TrustManager[] {tm}, null);
    HttpsURLConnection c =
        (HttpsURLConnection) new URL("https://" + host + ":" + port + path).openConnection();
    c.setSSLSocketFactory(tls.getSocketFactory());
    c.setHostnameVerifier((hostname, session) -> hostname.equals(host));
    c.setConnectTimeout(4000);
    c.setReadTimeout(8000);
    c.setInstanceFollowRedirects(false);
    c.setRequestProperty("Authorization", "Bearer " + e.store.credential("sync"));
    try {
      if (body != null) {
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "application/json");
        try (OutputStream out = c.getOutputStream()) {
          out.write(body.toString().getBytes(StandardCharsets.UTF_8));
        }
      }
      int code = c.getResponseCode();
      if (code != 200 && code != 409)
        throw new IOException(
            code == 401 ? "Pairing is no longer valid. Pair again." : "Desktop sync HTTP " + code);
      JSONObject out =
          new JSONObject(Store.readText(code == 409 ? c.getErrorStream() : c.getInputStream()));
      out.put("httpStatus", code);
      return out;
    } finally {
      c.disconnect();
    }
  }
  void pair(String text) {
    if (busy)
      return;
    busy = true;
    worker.execute(() -> {
      JSONObject old = e.store.sync();
      String oldToken = "";
      try {
        oldToken = e.store.credential("sync");
        String raw = text.trim();
        if (raw.startsWith("lights://"))
          raw = new String(Base64.getUrlDecoder().decode(raw.substring(9)), StandardCharsets.UTF_8);
        JSONObject cfg = new JSONObject(raw);
        Broadlink.address(cfg.getString("host"));
        String token = cfg.getString("token");
        if (token.length() < 20)
          throw new IOException("Invalid pairing code.");
        cfg.remove("token");
        e.store.credential("sync", token);
        e.store.sync(cfg);
        JSONObject boot = request("/v1/bootstrap", null);
        String key = boot.optString("apiKey");
        if (!key.isEmpty())
          e.store.credential("govee", key);
        JSONObject remote = boot.getJSONObject("routines"), local = e.store.routines();
        JSONArray merged =
            unionInitial(Store.array(local, "routines"), Store.array(remote, "routines"));
        e.store.routines(Store.obj("version", 1, "routines", merged));
        JSONObject prefs = boot.optJSONObject("settings");
        if (prefs != null) {
          prefs.remove("apiKey");
          e.store.settings(prefs);
        }
        JSONObject ir = boot.optJSONObject("infrared");
        if (ir != null)
          e.store.infrared(ir);
        cfg.put("baseRoutines", remote)
            .put("revision", boot.getString("revision"))
            .put("owner", boot.optString("owner", "desktop"));
        e.store.sync(cfg);
        status = "Paired with desktop";
        e.log("SYNC", status);
        e.refresh(true);
        e.changed("all");
      } catch (Exception ex) {
        try {
          e.store.sync(old);
          e.store.credential("sync", oldToken);
        } catch (Exception ignored) {
        }
        e.fail("PAIR", ex);
        status = "Pairing failed";
      } finally {
        busy = false;
        poll();
      }
    });
  }
  static JSONArray unionInitial(JSONArray local, JSONArray remote) throws Exception {
    JSONArray out = new JSONArray();
    Set<String> contents = new HashSet<>(), ids = new HashSet<>();
    for (JSONObject r : Store.objects(remote)) {
      out.put(r);
      contents.add(content(r));
      ids.add(r.optString("id"));
    }
    for (JSONObject r : Store.objects(local)) {
      if (contents.contains(content(r)))
        continue;
      JSONObject copy = Store.copy(r);
      if (ids.contains(copy.optString("id")))
        copy.put("id", UUID.randomUUID().toString());
      out.put(copy);
    }
    return out;
  }
  static String canonical(Object value) throws Exception {
    if (value instanceof JSONObject) {
      JSONObject o = (JSONObject) value;
      List<String> keys = new ArrayList<>();
      for (Iterator<String> i = o.keys(); i.hasNext();) keys.add(i.next());
      Collections.sort(keys);
      StringBuilder b = new StringBuilder("{");
      for (String k : keys)
        b.append(JSONObject.quote(k)).append(':').append(canonical(o.get(k))).append(',');
      return b.append('}').toString();
    }
    if (value instanceof JSONArray) {
      StringBuilder b = new StringBuilder("[");
      JSONArray a = (JSONArray) value;
      for (int i = 0; i < a.length(); i++) b.append(canonical(a.get(i))).append(',');
      return b.append(']').toString();
    }
    return value instanceof String ? JSONObject.quote((String) value) : String.valueOf(value);
  }
  static String content(JSONObject r) throws Exception {
    JSONObject c = Store.copy(r);
    c.remove("id");
    return canonical(c);
  }
  static Map<String, JSONObject> indexed(JSONObject root) {
    Map<String, JSONObject> m = new LinkedHashMap<>();
    for (JSONObject r : Store.objects(Store.array(root, "routines"))) m.put(r.optString("id"), r);
    return m;
  }
  static boolean same(JSONObject a, JSONObject b) throws Exception {
    return a == null ? b == null : b != null && canonical(a).equals(canonical(b));
  }
  static JSONObject merge(JSONObject base, JSONObject local, JSONObject remote) throws Exception {
    Map<String, JSONObject> b = indexed(base), l = indexed(local), r = indexed(remote);
    Set<String> ids = new LinkedHashSet<>(r.keySet());
    ids.addAll(l.keySet());
    ids.addAll(b.keySet());
    JSONArray out = new JSONArray();
    for (String id : ids) {
      JSONObject bv = b.get(id), lv = l.get(id), rv = r.get(id), chosen;
      if (same(lv, bv))
        chosen = rv;
      else if (same(rv, bv) || same(lv, rv))
        chosen = lv;
      else if (lv == null)
        chosen = rv;
      else if (rv == null)
        chosen = lv;
      else {
        out.put(rv);
        chosen = Store.copy(lv);
        chosen.put("id", UUID.randomUUID().toString())
            .put("name", lv.optString("name") + " (phone conflict copy)");
      }
      if (chosen != null)
        out.put(chosen);
    }
    return Store.obj("version", 1, "routines", out);
  }
  void poll() {
    if (busy || e.store.sync().optString("host").isEmpty())
      return;
    busy = true;
    worker.execute(() -> {
      try {
        JSONObject remote = request("/v1/snapshot", null);
        for (int attempt = 0; attempt < 3; attempt++) {
          JSONObject cfg = e.store.sync(), base = cfg.optJSONObject("baseRoutines");
          if (base == null)
            base = Store.obj("version", 1, "routines", new JSONArray());
          JSONObject local = e.store.routines(),
                     merged = merge(base, local, remote.getJSONObject("routines"));
          if (!same(merged, remote.getJSONObject("routines"))) {
            JSONObject result = request("/v1/routines",
                Store.obj("base", remote.getString("revision"), "routines", merged));
            if (result.optInt("httpStatus") == 409) {
              remote = result;
              continue;
            }
            remote = result;
          }
          // Preserve edits made while the HTTP request was in flight.
          synchronized (e.store) {
            JSONObject now = e.store.routines();
            JSONObject resolved = merge(local, now, remote.getJSONObject("routines"));
            if (!same(now, resolved)) {
              e.store.routines(resolved);
              e.changed("routines");
            }
            cfg = e.store.sync();
            cfg.put("baseRoutines", remote.getJSONObject("routines"))
                .put("revision", remote.getString("revision"))
                .put("owner", remote.optString("owner", "desktop"));
            e.store.sync(cfg);
          }
          break;
        }
        if (!serverInstance.equals(remote.optString("instance"))
            || sequence != remote.optLong("sequence")) {
          serverInstance = remote.optString("instance");
          sequence = remote.optLong("sequence");
          e.refresh(false);
        }
        status = "Connected · schedules run on " + remote.optString("owner", "desktop");
        e.changed("sync");
      } catch (Exception ex) {
        status = "Desktop offline · edits saved on this phone";
        if (System.currentTimeMillis() - lastError > 60000) {
          lastError = System.currentTimeMillis();
          e.log("SYNC", status);
        }
        e.changed("sync");
      } finally {
        busy = false;
      }
    });
  }
  void signal(String id) {
    if (e.store.sync().optString("host").isEmpty())
      return;
    worker.execute(() -> {
      try {
        request("/v1/event", Store.obj("device", id));
      } catch (Exception ignored) {
      }
    });
  }
  void owner(String owner) {
    worker.execute(() -> {
      try {
        request("/v1/owner", Store.obj("owner", owner));
        poll();
      } catch (Exception ex) {
        e.fail("SYNC", ex);
      }
    });
  }
  boolean phoneOwnsSchedules() {
    return e.store.sync().optString("host").isEmpty()
        || e.store.sync().optString("owner", "desktop").equals("phone");
  }
}
