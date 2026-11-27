package com.voncloft.lights;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import javax.crypto.Cipher;
import javax.crypto.spec.*;

/** BroadLink LAN protocol, compatible with python-broadlink (MIT). No cloud or Python required. */
final class Broadlink {
  static final byte[] INITIAL = hex("097628343fe99e23765c1513accf8b02"),
                      IV = hex("562e17996d093d28ddb3ba695a2e6f58");
  static final Set<Integer> OLD = new HashSet<>(Arrays.asList(0x2737, 0x278f, 0x27b7, 0x27c2,
      0x27c7, 0x27cc, 0x27cd, 0x27d0, 0x27d1, 0x27d3, 0x27dc, 0x27de, 0x2712, 0x272a, 0x273d,
      0x277c, 0x2783, 0x2787, 0x278b, 0x2797, 0x279d, 0x27a1, 0x27a6, 0x27a9, 0x27c3));
  static final Set<Integer> NEW =
      new HashSet<>(Arrays.asList(0x5f36, 0x6507, 0x6508, 0x51da, 0x5209, 0x520c, 0x520d, 0x5211,
          0x5212, 0x5216, 0x521c, 0x6070, 0x610e, 0x610f, 0x62bc, 0x62be, 0x6364, 0x648d, 0x6539,
          0x653a, 0x520b, 0x5213, 0x5218, 0x6026, 0x6184, 0x61a2, 0x649b, 0x653c));
  static class Hub {
    String host, id, name;
    int type;
    boolean locked;
  }
  static class DeviceError extends IOException {
    final int code;
    DeviceError(int c) {
      super(c == -1 || c == -7
              ? "Hub authentication failed. Disable Lock device in the BroadLink app."
              : "BroadLink error " + c);
      code = c;
    }
  }
  static byte[] hex(String s) {
    byte[] b = new byte[s.length() / 2];
    for (int i = 0; i < b.length; i++)
      b[i] = (byte) Integer.parseInt(s.substring(i * 2, i * 2 + 2), 16);
    return b;
  }
  static String hex(byte[] b) {
    StringBuilder s = new StringBuilder();
    for (byte v : b) s.append(String.format(Locale.ROOT, "%02x", v & 255));
    return s.toString();
  }
  static int u16(byte[] p, int i) {
    return (p[i] & 255) | ((p[i + 1] & 255) << 8);
  }
  static void put16(byte[] p, int i, int v) {
    p[i] = (byte) v;
    p[i + 1] = (byte) (v >> 8);
  }
  static int checksum(byte[] p) {
    int n = 0xbeaf;
    for (byte b : p) n += b & 255;
    return n & 65535;
  }
  static InetAddress address(String ip) throws IOException {
    if (!ip.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}"))
      throw new IOException("Enter the hub's IPv4 address.");
    byte[] b = new byte[4];
    String[] a = ip.split("\\.");
    for (int i = 0; i < 4; i++) {
      int v = Integer.parseInt(a[i]);
      if (v > 255)
        throw new IOException("Invalid IPv4 address.");
      b[i] = (byte) v;
    }
    InetAddress out = InetAddress.getByAddress(b);
    if (out.isAnyLocalAddress() || out.isLoopbackAddress() || out.isMulticastAddress()
        || ip.equals("255.255.255.255"))
      throw new IOException("Enter the hub's own IPv4 address.");
    return out;
  }
  static byte[] code(String s) throws IOException {
    if (s == null || s.length() > 90000)
      throw new IOException("Invalid infrared code.");
    byte[] b;
    try {
      b = Base64.getDecoder().decode(s);
    } catch (IllegalArgumentException e) {
      throw new IOException("Invalid infrared code.");
    }
    if (b.length < 6 || b[0] != 0x26 || u16(b, 2) < 2 || u16(b, 2) > b.length - 4)
      throw new IOException("Incomplete BroadLink infrared code. Learn the button again.");
    return b;
  }
  static byte[] helloPacket() {
    byte[] p = new byte[48];
    Calendar c = Calendar.getInstance();
    int zone = c.getTimeZone().getOffset(c.getTimeInMillis()) / 3600000;
    for (int i = 0; i < 4; i++) p[8 + i] = (byte) (zone >> (i * 8));
    put16(p, 12, c.get(Calendar.YEAR));
    p[14] = (byte) c.get(Calendar.MINUTE);
    p[15] = (byte) c.get(Calendar.HOUR_OF_DAY);
    p[16] = (byte) (c.get(Calendar.YEAR) % 100);
    p[17] = (byte) ((c.get(Calendar.DAY_OF_WEEK) + 5) % 7 + 1);
    p[18] = (byte) c.get(Calendar.DAY_OF_MONTH);
    p[19] = (byte) (c.get(Calendar.MONTH) + 1);
    p[38] = 6;
    put16(p, 32, checksum(p));
    return p;
  }
  static Hub parseHello(byte[] p, String host) throws IOException {
    if (p.length < 128)
      throw new IOException("Short hub discovery reply.");
    int type = u16(p, 52);
    if (!OLD.contains(type) && !NEW.contains(type))
      throw new IOException("Not a supported BroadLink infrared hub.");
    Hub h = new Hub();
    h.host = host;
    h.type = type;
    byte[] mac = new byte[6];
    for (int i = 0; i < 6; i++) mac[i] = p[63 - i];
    h.id = hex(mac);
    int end = 64;
    while (end < 127 && p[end] != 0) end++;
    h.name = new String(p, 64, end - 64, StandardCharsets.UTF_8);
    if (h.name.isEmpty())
      h.name = NEW.contains(type) ? "BroadLink RM4 / Mini" : "BroadLink Mini / Pro";
    h.locked = p[127] != 0;
    return h;
  }
  static List<Hub> discover(String host) throws Exception {
    Map<String, Hub> found = new LinkedHashMap<>();
    Set<InetAddress> targets = new HashSet<>();
    if (host != null)
      targets.add(address(host));
    else {
      targets.add(InetAddress.getByName("255.255.255.255"));
      Enumeration<NetworkInterface> ns = NetworkInterface.getNetworkInterfaces();
      while (ns.hasMoreElements())
        for (InterfaceAddress a : ns.nextElement().getInterfaceAddresses())
          if (a.getBroadcast() != null)
            targets.add(a.getBroadcast());
    }
    try (DatagramSocket s = new DatagramSocket()) {
      s.setBroadcast(true);
      s.setSoTimeout(450);
      byte[] p = helloPacket();
      long end = System.nanoTime() + 5_000_000_000L, next = 0;
      while (System.nanoTime() < end && !Thread.currentThread().isInterrupted()) {
        if (System.nanoTime() > next) {
          for (InetAddress target : targets) s.send(new DatagramPacket(p, p.length, target, 80));
          next = System.nanoTime() + 1_000_000_000L;
        }
        try {
          byte[] b = new byte[2048];
          DatagramPacket r = new DatagramPacket(b, b.length);
          s.receive(r);
          if (host != null && !r.getAddress().equals(targets.iterator().next()))
            continue;
          Hub h;
          try {
            h = parseHello(Arrays.copyOf(b, r.getLength()), r.getAddress().getHostAddress());
          } catch (IOException ignored) {
            continue;
          }
          found.put(h.id, h);
          if (host != null)
            break;
        } catch (SocketTimeoutException ignored) {
        }
      }
    }
    if (host != null && found.isEmpty())
      throw new IOException(
          "Hub did not respond. Check Wi-Fi, its address, and local-network access.");
    return new ArrayList<>(found.values());
  }
  final Hub hub;
  byte[] key = INITIAL.clone(), id = new byte[4];
  int count = new Random().nextInt(32768) | 32768;
  final int port;
  Broadlink(Hub h) {
    this(h, 80);
  }
  Broadlink(Hub h, int p) {
    hub = h;
    port = p;
  }
  static Broadlink connect(String host, String expected) throws Exception {
    Hub h = discover(host).get(0);
    if (!h.id.equals(expected))
      throw new IOException("A different hub is using that address. Discover hubs again.");
    if (h.locked)
      throw new IOException("Turn off Lock device in the BroadLink phone app.");
    Broadlink b = new Broadlink(h);
    b.auth();
    return b;
  }
  byte[] crypt(byte[] data, int mode) throws Exception {
    Cipher c = Cipher.getInstance("AES/CBC/NoPadding");
    c.init(mode, new SecretKeySpec(key, "AES"), new IvParameterSpec(IV));
    return c.doFinal(data);
  }
  byte[] packet(int command, byte[] payload) throws Exception {
    byte[] p = new byte[56];
    System.arraycopy(hex("5aa5aa555aa5aa55"), 0, p, 0, 8);
    put16(p, 36, hub.type);
    put16(p, 38, command);
    count = ((count + 1) | 32768) & 65535;
    put16(p, 40, count);
    byte[] mac = hex(hub.id);
    for (int i = 0; i < 6; i++) p[42 + i] = mac[5 - i];
    System.arraycopy(id, 0, p, 48, 4);
    put16(p, 52, checksum(payload));
    byte[] enc =
        crypt(Arrays.copyOf(payload, ((payload.length + 15) / 16) * 16), Cipher.ENCRYPT_MODE);
    p = Arrays.copyOf(p, p.length + enc.length);
    System.arraycopy(enc, 0, p, 56, enc.length);
    put16(p, 32, checksum(p));
    return p;
  }
  byte[] exchange(int command, byte[] payload) throws Exception {
    byte[] p = packet(command, payload), reply;
    try (DatagramSocket s = new DatagramSocket()) {
      s.connect(InetAddress.getByName(hub.host), port);
      s.setSoTimeout(5000);
      s.send(new DatagramPacket(p, p.length));
      byte[] b = new byte[65507];
      DatagramPacket r = new DatagramPacket(b, b.length);
      try {
        s.receive(r);
      } catch (SocketTimeoutException e) {
        throw new IOException("Hub timed out. A sent command may already have reached it; check "
                              + "the appliance before retrying.");
      }
      reply = Arrays.copyOf(b, r.getLength());
    }
    if (reply.length < 56)
      throw new IOException("Short hub reply.");
    int claimed = u16(reply, 32);
    reply[32] = reply[33] = 0;
    if (checksum(reply) != claimed)
      throw new IOException("Invalid hub reply checksum.");
    int err = (short) u16(reply, 34);
    if (err != 0)
      throw new DeviceError(err);
    if ((reply.length - 56) % 16 != 0)
      throw new IOException("Malformed encrypted hub reply.");
    byte[] out = crypt(Arrays.copyOfRange(reply, 56, reply.length), Cipher.DECRYPT_MODE);
    if (out.length > 0 && u16(reply, 52) != checksum(out))
      throw new IOException("Invalid hub payload checksum.");
    return out;
  }
  void auth() throws Exception {
    byte[] p = new byte[80];
    Arrays.fill(p, 4, 20, (byte) 0x31);
    p[30] = p[45] = 1;
    System.arraycopy("Test 1".getBytes(StandardCharsets.US_ASCII), 0, p, 48, 6);
    byte[] out = exchange(0x65, p);
    if (out.length < 20)
      throw new IOException("Short authentication reply.");
    id = Arrays.copyOfRange(out, 0, 4);
    key = Arrays.copyOfRange(out, 4, 20);
  }
  byte[] remote(int command, byte[] data) throws Exception {
    boolean modern = NEW.contains(hub.type);
    int offset = modern ? 6 : 4;
    byte[] p = new byte[offset + data.length];
    if (modern)
      put16(p, 0, data.length + 4);
    p[modern ? 2 : 0] = (byte) command;
    System.arraycopy(data, 0, p, offset, data.length);
    byte[] out = exchange(0x6a, p);
    if (out.length < offset)
      throw new IOException("Short remote reply.");
    int end = modern ? u16(out, 0) + 2 : out.length;
    if (end < offset || end > out.length)
      throw new IOException("Invalid remote reply length.");
    return Arrays.copyOfRange(out, offset, end);
  }
  void send(String code) throws Exception {
    remote(2, code(code));
  }
  String learn(Runnable ready) throws Exception {
    remote(3, new byte[0]);
    ready.run();
    long end = System.nanoTime() + 30_000_000_000L;
    while (System.nanoTime() < end) {
      if (Thread.currentThread().isInterrupted())
        throw new InterruptedException("Learning canceled.");
      try {
        byte[] b = remote(4, new byte[0]);
        if (b.length >= 6 && b[0] == 0x26) {
          String s = Base64.getEncoder().encodeToString(b);
          code(s);
          return s;
        }
      } catch (DeviceError e) {
        if (e.code != -5)
          throw e;
      }
      Thread.sleep(250);
    }
    throw new IOException(
        "No infrared signal learned. Point the remote at the Mini and try again.");
  }
}
