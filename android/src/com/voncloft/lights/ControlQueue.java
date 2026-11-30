package com.voncloft.lights;

import java.util.*;
import java.util.concurrent.*;

/** One request at a time per bulb; unrelated bulbs never share a blocked connection. */
final class ControlQueue {
  interface Action {
    void run(Command command);
  }
  static final class Command {
    final String device, property;
    final Action action;
    final long created = System.nanoTime();
    volatile String status = "Queued";
    int attempts;
    Command(String device, String property, Action action) {
      this.device = device;
      this.property = property;
      this.action = action;
    }
  }
  private final Executor executor;
  private final Map<String, LinkedHashMap<String, Command>> waiting = new HashMap<>();
  private final Map<String, Map<String, Command>> latest = new HashMap<>();
  private final Set<String> running = new HashSet<>();
  private final Map<String, Long> lastStarted = new HashMap<>();
  private long lastAccountStart;
  ControlQueue(Executor executor) {
    this.executor = executor;
  }

  synchronized Command submit(
      String device, String property, boolean off, boolean deferred, Action action) {
    if (off) {
      latest.remove(device);
      waiting.remove(device);
    }
    Map<String, Command> current = latest.computeIfAbsent(device, k -> new HashMap<>());
    if (!current.containsKey(property) && size() >= 256)
      throw new RejectedExecutionException("Too many pending controls. Try again shortly.");
    Command command = new Command(device, property, action);
    current.put(property, command);
    if (!deferred)
      add(command);
    return command;
  }
  synchronized boolean current(Command command) {
    Map<String, Command> values = latest.get(command.device);
    return values != null && values.get(command.property) == command;
  }
  synchronized void retry(Command command) {
    if (current(command)) {
      command.status = "Queued";
      add(command);
    }
  }
  synchronized void complete(Command command) {
    Map<String, Command> values = latest.get(command.device);
    if (values != null) {
      values.remove(command.property, command);
      if (values.isEmpty())
        latest.remove(command.device);
    }
  }
  synchronized int size() {
    int n = 0;
    for (Map<String, Command> values : latest.values()) n += values.size();
    return n;
  }
  synchronized String status(String device) {
    Map<String, Command> values = latest.get(device);
    if (values == null || values.isEmpty())
      return "";
    String status = "Queued";
    for (Command c : values.values()) {
      if (c.status.startsWith("Retrying"))
        return c.status;
      if (c.status.equals("Sending"))
        status = c.status;
    }
    return status + (values.size() > 1 ? " · " + values.size() + " controls pending" : "");
  }
  private void add(Command command) {
    LinkedHashMap<String, Command> q =
        waiting.computeIfAbsent(command.device, k -> new LinkedHashMap<>());
    q.remove(command.property);
    q.put(command.property, command);
    start(command.device);
  }
  private void start(String device) {
    if (running.contains(device) || !waiting.containsKey(device))
      return;
    running.add(device);
    executor.execute(() -> drainOne(device));
  }
  private void drainOne(String device) {
    try {
      Command command;
      long delay;
      synchronized (this) {
        LinkedHashMap<String, Command> q = waiting.get(device);
        if (q == null || q.isEmpty())
          return;
        command = q.remove(q.keySet().iterator().next());
        if (q.isEmpty())
          waiting.remove(device);
        delay = Math.max(0,
            550
                - TimeUnit.NANOSECONDS.toMillis(
                    System.nanoTime() - lastStarted.getOrDefault(device, 0L)));
      }
      if (delay > 0)
        Thread.sleep(delay);
      // Leave headroom below the account limit as a room may contain many bulbs.
      long sendAt;
      synchronized (this) {
        if (!current(command))
          return;
        sendAt = Math.max(System.nanoTime(), lastAccountStart + TimeUnit.MILLISECONDS.toNanos(110));
        lastAccountStart = sendAt;
      }
      long pause = sendAt - System.nanoTime();
      if (pause > 0)
        TimeUnit.NANOSECONDS.sleep(pause);
      synchronized (this) {
        if (!current(command))
          return;
        lastStarted.put(device, System.nanoTime());
      }
      command.action.run(command);
    } catch (InterruptedException ex) {
      Thread.currentThread().interrupt();
    } finally {
      synchronized (this) {
        running.remove(device);
        start(device);
      }
    }
  }
}
