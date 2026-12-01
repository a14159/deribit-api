package io.contek.invoker.deribit.api.websocket.market;

import io.contek.invoker.commons.actor.IActor;
import io.contek.invoker.commons.websocket.WebSocketContext;
import io.contek.invoker.deribit.api.websocket.WebSocketApi;

import javax.annotation.concurrent.ThreadSafe;
import java.util.HashMap;
import java.util.Map;

/**
 * Do not call the channel getters from a callback of a consumer of this API ({@code onNext}, {@code onStateChange},
 * {@code getState}), or while holding a lock that such a callback takes: this can deadlock.
 */
@ThreadSafe
public final class MarketWebSocketApi extends WebSocketApi {

  private final Map<BookSnapshotChannel.Id, BookSnapshotChannel> bookSnapshotChannels = new HashMap<>();
  private final Map<TradesChannel.Id, TradesChannel> tradesChannels = new HashMap<>();

  public MarketWebSocketApi(IActor actor, WebSocketContext context) {
    super(actor, context);
  }

  public BookSnapshotChannel getBookSnapshotChannel(
      String instrumentName, String group, int depth, String interval) {
    return getOrAttach(
        bookSnapshotChannels,
        BookSnapshotChannel.Id.of(instrumentName, group, depth, interval),
        BookSnapshotChannel::new);
  }

  public TradesChannel getTradesChannel(String instrumentName, String interval) {
    return getOrAttach(tradesChannels, TradesChannel.Id.of(instrumentName, interval), TradesChannel::new);
  }
}
