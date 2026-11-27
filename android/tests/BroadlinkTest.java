package com.voncloft.lights;
import java.net.*;
import java.util.*;
import java.io.*;
import java.util.concurrent.*;
import javax.crypto.Cipher;
public class BroadlinkTest {
  static void check(boolean ok, String why) {
    if (!ok)
      throw new AssertionError(why);
  }
  static byte[] response(Broadlink b, byte[] payload, int error) throws Exception {
    byte[] h = new byte[56];
    Broadlink.put16(h, 34, error);
    Broadlink.put16(h, 52, Broadlink.checksum(payload));
    byte[] enc =
        b.crypt(Arrays.copyOf(payload, (payload.length + 15) / 16 * 16), Cipher.ENCRYPT_MODE);
    byte[] out = Arrays.copyOf(h, 56 + enc.length);
    System.arraycopy(enc, 0, out, 56, enc.length);
    Broadlink.put16(out, 32, Broadlink.checksum(out));
    return out;
  }
  public static void main(String[] args) throws Exception {
    byte[] h = new byte[128];
    Broadlink.put16(h, 52, 0x520c);
    byte[] mac = Broadlink.hex("a8ddec05199c");
    for (int i = 0; i < 6; i++) h[63 - i] = mac[i];
    Broadlink.Hub hub = Broadlink.parseHello(h, "127.0.0.1");
    check(hub.id.equals("a8ddec05199c") && Broadlink.NEW.contains(hub.type),
        "RM4 identity / framing");
    for (String bad : new String[] {"", "AAAA", "JgABAA=="}) {
      try {
        Broadlink.code(bad);
        throw new AssertionError("invalid code accepted");
      } catch (IOException expected) {
      }
    }
    for (String bad : new String[] {
             "127.0.0.1", "0.0.0.0", "255.255.255.255", "224.0.0.1", "999.1.2.3", "example.com"}) {
      try {
        Broadlink.address(bad);
        throw new AssertionError("invalid address accepted");
      } catch (IOException expected) {
      }
    }
    byte[] ir = new byte[] {0x26, 0, 2, 0, 0x11, 0x22};
    String code = Base64.getEncoder().encodeToString(ir);
    check(Arrays.equals(Broadlink.code(code), ir), "IR validation");
    try (DatagramSocket server = new DatagramSocket(0, InetAddress.getLoopbackAddress())) {
      Broadlink client = new Broadlink(hub, server.getLocalPort()), fake = new Broadlink(hub);
      client.count = 0x9000;
      ExecutorService ex = Executors.newSingleThreadExecutor();
      Future<?> test = ex.submit(() -> {
        try {
          for (int i = 0; i < 4; i++) {
            byte[] raw = new byte[4096];
            DatagramPacket p = new DatagramPacket(raw, raw.length);
            server.receive(p);
            raw = Arrays.copyOf(raw, p.getLength());
            byte[] plain = fake.crypt(Arrays.copyOfRange(raw, 56, raw.length), Cipher.DECRYPT_MODE);
            byte[] payload;
            if (i == 0) {
              check(Broadlink.u16(raw, 38) == 0x65, "authentication command");
              check(plain[4] == 0x31, "auth body");
              payload = new byte[32];
              payload[0] = 7;
              Arrays.fill(payload, 4, 20, (byte) 0x42);
            } else {
              check(Broadlink.u16(raw, 38) == 0x6a, "remote command");
              int cmd = Broadlink.u16(plain, 2);
              if (i == 1) {
                check(cmd == 2 && Broadlink.u16(plain, 0) == ir.length + 4, "modern send framing");
                check(Arrays.equals(Arrays.copyOfRange(plain, 6, 6 + ir.length), ir),
                    "correct IR bytes");
              }
              if (i == 2)
                check(cmd == 3, "enter learning");
              if (i == 3)
                check(cmd == 4, "poll learning");
              payload = new byte[i == 3 ? 12 : 6];
              Broadlink.put16(payload, 0, i == 3 ? 10 : 4);
              if (i == 3)
                System.arraycopy(ir, 0, payload, 6, ir.length);
            }
            byte[] out = response(fake, payload, 0);
            server.send(new DatagramPacket(out, out.length, p.getAddress(), p.getPort()));
            if (i == 0) {
              fake.id[0] = 7;
              Arrays.fill(fake.key, (byte) 0x42);
            }
          }
        } catch (Exception err) {
          throw new RuntimeException(err);
        }
      });
      client.auth();
      check(client.id[0] == 7, "session ID");
      client.send(code);
      String learned = client.learn(() -> {});
      check(Arrays.equals(Broadlink.code(learned), ir), "learning result");
      test.get(10, TimeUnit.SECONDS);
      ex.shutdownNow();
    }
    Broadlink compare = new Broadlink(hub);
    compare.count = 0x9000;
    byte[] body = new byte[12];
    body[0] = 10;
    body[2] = 2;
    System.arraycopy(ir, 0, body, 6, 6);
    System.out.println("PACKET=" + Broadlink.hex(compare.packet(0x6a, body)));
    System.out.println("PASS: address validation, malformed codes, RM4 identity, AES "
                       + "authentication, sending and learning against simulated hub.");
  }
}
