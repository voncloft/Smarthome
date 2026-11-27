package com.voncloft.lights;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.*;

final class Govee {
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
    c.setConnectTimeout(12000);
    c.setReadTimeout(15000);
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
      if (status == 401 || status == 403)
        throw new IOException("Govee rejected the API key. Update it in Settings.");
      if (status == 429)
        throw new IOException(
            "Govee rate limit reached. Wait before retrying; increase audio command gaps.");
      if (status < 200 || status >= 300)
        throw new IOException("Govee HTTP " + status);
      JSONObject out = new JSONObject(Store.readText(c.getInputStream()));
      if (out.optInt("code", 200) != 200)
        throw new IOException("Govee error " + out.optInt("code") + ": "
            + out.optString("message", "Request failed"));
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
