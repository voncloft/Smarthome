package com.voncloft.lights;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.*;

final class Govee {
  static final class ApiException extends IOException {
    final int code;
    final long retryAfterMs;
    ApiException(int code, String message, long retryAfterMs) {
      super(message);
      this.code = code;
      this.retryAfterMs = retryAfterMs;
    }
  }
  static long retryDelay(Exception error, int attempt) {
    if (attempt >= 3 || !(error instanceof IOException)
        || error instanceof javax.net.ssl.SSLException)
      return -1;
    if (error instanceof ApiException) {
      ApiException api = (ApiException) error;
      if (api.code != 408 && api.code != 429 && (api.code < 500 || api.code > 599))
        return -1;
      return Math.max(api.retryAfterMs, api.code == 429 ? 2000L * attempt : 1000L * attempt);
    }
    return 1000L * attempt;
  }
  static long retryAfter(String header) {
    if (header == null)
      return 0;
    try {
      return Math.max(0, Math.min(86400, Long.parseLong(header.trim()))) * 1000;
    } catch (NumberFormatException ignored) {
      try {
        java.text.SimpleDateFormat format =
            new java.text.SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US);
        return Math.max(0, format.parse(header).getTime() - System.currentTimeMillis());
      } catch (Exception invalid) {
        return 0;
      }
    }
  }
  static ApiException apiError(int code, String message, long delay) {
    if (code == 401 || code == 403)
      message = "Govee rejected the API key. Update it in Settings.";
    else if (code == 429)
      message = "Govee rate limit reached. Try again shortly; reduce audio command frequency.";
    return new ApiException(code, message, delay);
  }
  interface Transport {
    JSONObject request(String path, JSONObject body, String key) throws Exception;
  }
  final Transport transport;
  Govee() {
    this(Govee::https);
  }
  Govee(Transport t) {
    transport = t;
  }
  static JSONObject https(String path, JSONObject body, String key) throws Exception {
    HttpURLConnection c =
        (HttpURLConnection) new URL("https://openapi.api.govee.com/router/api/v1/" + path)
            .openConnection();
    c.setConnectTimeout(5000);
    c.setReadTimeout(8000);
    c.setInstanceFollowRedirects(false);
    c.setRequestProperty("Govee-API-Key", key);
    c.setRequestProperty("Accept", "application/json");
    try {
      if (body != null) {
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "application/json");
        try (OutputStream s = c.getOutputStream()) {
          s.write(body.toString().getBytes(StandardCharsets.UTF_8));
        }
      }
      int status = c.getResponseCode();
      long delay = retryAfter(c.getHeaderField("Retry-After"));
      if (status < 200 || status >= 300)
        throw apiError(status, "Govee HTTP " + status, delay);
      JSONObject out = new JSONObject(Store.readText(c.getInputStream()));
      if (out.optInt("code", 200) != 200)
        throw apiError(out.optInt("code"),
            "Govee error " + out.optInt("code") + ": " + out.optString("message", "Request failed"),
            delay);
      return out;
    } finally {
      c.disconnect();
    }
  }
  static JSONObject envelope(JSONObject p) {
    return Store.obj("requestId", UUID.randomUUID().toString(), "payload", p);
  }
  static JSONArray extract(Object v) {
    if (v instanceof JSONArray)
      return (JSONArray) v;
    if (v instanceof JSONObject) {
      JSONObject o = (JSONObject) v;
      for (String k : new String[] {"devices", "data", "list", "items"})
        if (o.optJSONArray(k) != null)
          return o.optJSONArray(k);
    }
    return new JSONArray();
  }
  JSONArray devices(String key) throws Exception {
    JSONObject o = transport.request("user/devices", null, key);
    for (String k : new String[] {"data", "payload", "devices"}) {
      JSONArray a = extract(o.opt(k));
      if (a.length() > 0)
        return a;
    }
    return new JSONArray();
  }
  JSONObject state(JSONObject d, String key) throws Exception {
    JSONObject o = transport.request("device/state",
        envelope(Store.obj("device", d.getString("device"), "sku", d.getString("sku"))), key);
    JSONObject out = new JSONObject();
    for (JSONObject cap : Store.objects(Store.array(
             o.optJSONObject("payload") == null ? new JSONObject() : o.getJSONObject("payload"),
             "capabilities"))) {
      JSONObject s = cap.optJSONObject("state");
      if (s != null)
        out.put(cap.getString("instance"), s.opt("value"));
    }
    return out;
  }
  static String type(String instance) {
    return instance.equals("powerSwitch") ? "devices.capabilities.on_off"
        : instance.equals("brightness")   ? "devices.capabilities.range"
                                          : "devices.capabilities.color_setting";
  }
  void control(JSONObject d, String instance, int value, String key) throws Exception {
    transport.request("device/control",
        envelope(Store.obj("device", d.getString("device"), "sku", d.getString("sku"), "capability",
            Store.obj("type", type(instance), "instance", instance, "value", value))),
        key);
  }
  static boolean supports(JSONObject d, String instance) {
    JSONArray caps = d.optJSONArray("capabilities");
    if (caps == null || caps.length() == 0)
      return true;
    for (JSONObject c : Store.objects(caps))
      if (c.optString("instance").equals(instance))
        return true;
    return false;
  }
  static int constrained(JSONObject d, String instance, int value) {
    for (JSONObject c : Store.objects(Store.array(d, "capabilities")))
      if (c.optString("instance").equals(instance)) {
        JSONObject p = c.optJSONObject("parameters");
        JSONObject range = p == null ? null : p.optJSONObject("range");
        if (range != null)
          return Store.clamp(value, range.optInt("min", value), range.optInt("max", value));
      }
    return value;
  }
}
