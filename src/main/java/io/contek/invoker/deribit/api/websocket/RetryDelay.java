package io.contek.invoker.deribit.api.websocket;

import javax.annotation.concurrent.Immutable;
import java.util.concurrent.TimeUnit;

/** How long to wait for a reply, or before retrying a rejected request: 5 s, doubling with each failure up to 40 s. */
@Immutable
final class RetryDelay {

  private static final long MIN_NANOS = TimeUnit.SECONDS.toNanos(5);
  private static final int MAX_DOUBLINGS = 3;

  private RetryDelay() {}

  static long nanos(int failures) {
    return MIN_NANOS << Math.min(failures, MAX_DOUBLINGS);
  }
}
