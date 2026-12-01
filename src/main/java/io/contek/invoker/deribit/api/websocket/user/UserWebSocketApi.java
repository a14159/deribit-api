package io.contek.invoker.deribit.api.websocket.user;

import io.contek.invoker.commons.actor.IActor;
import io.contek.invoker.commons.websocket.WebSocketContext;
import io.contek.invoker.deribit.api.websocket.WebSocketApi;

import javax.annotation.concurrent.GuardedBy;
import javax.annotation.concurrent.ThreadSafe;
import java.util.HashMap;
import java.util.Map;

/**
 * Do not call the channel getters from a callback of a consumer or listener of this API ({@code onNext},
 * {@code onStateChange}, {@code getState}, {@code onNextRawMessage}), or while holding a lock that such a callback
 * takes: this can deadlock.
 */
@ThreadSafe
public final class UserWebSocketApi extends WebSocketApi {

  private final Map<UserOrdersChannel.Id, UserOrdersChannel> userOrdersChannels = new HashMap<>();
  private final Map<UserChangesChannel.Id, UserChangesChannel> userChangesChannels = new HashMap<>();
  private final Map<UserTradesChannel.Id, UserTradesChannel> userTradesChannels = new HashMap<>();
  private final Map<UserTickersChannel.Id, UserTickersChannel> userTickersChannels = new HashMap<>();
  private final Map<UserFullTickersChannel.Id, UserFullTickersChannel> userFullTickersChannels = new HashMap<>();
  private final Map<UserBookChangeChannel.Id, UserBookChangeChannel> bookChangeChannels = new HashMap<>();

  private final Object orderEditLock = new Object();
  @GuardedBy("orderEditLock")
  private UserOrdersEditChannel orderEditChannel;

  public UserWebSocketApi(IActor actor, WebSocketContext context) {
    super(actor, context);
  }

  public UserOrdersChannel getUserOrdersChannel(String kind, String currency, String interval) {
    return getUserOrdersChannel(UserOrdersChannel.Id.of(kind, currency, interval));
  }

  public UserOrdersChannel getUserOrdersChannel(String instrumentName, String interval) {
    return getUserOrdersChannel(UserOrdersChannel.Id.of(instrumentName, interval));
  }

  public UserChangesChannel getUserChangesChannel(String kind, String currency, String interval) {
    return getUserChangesChannel(UserChangesChannel.Id.of(kind, currency, interval));
  }

  public UserChangesChannel getUserChangesChannel(String instrumentName, String interval) {
    return getUserChangesChannel(UserChangesChannel.Id.of(instrumentName, interval));
  }

  public UserTradesChannel getUserTradesChannel(String kind, String currency, String interval) {
    return getUserTradesChannel(UserTradesChannel.Id.of(kind, currency, interval));
  }

  public UserTradesChannel getUserTradesChannel(String instrumentName, String interval) {
    return getUserTradesChannel(UserTradesChannel.Id.of(instrumentName, interval));
  }

  public UserBookChangeChannel getBookChangeChannel(String instrumentName, String interval) {
    return getOrAttach(
        bookChangeChannels, UserBookChangeChannel.Id.of(instrumentName, interval), UserBookChangeChannel::new);
  }

  public UserTickersChannel getUserTickersChannel(String instrument, String interval) {
    return getOrAttach(userTickersChannels, UserTickersChannel.Id.of(instrument, interval), UserTickersChannel::new);
  }

  public UserFullTickersChannel getUserFullTickersChannel(String instrument, String interval) {
    return getOrAttach(
        userFullTickersChannels, UserFullTickersChannel.Id.of(instrument, interval), UserFullTickersChannel::new);
  }

  public UserOrdersEditChannel getUserOrdersEditChannel() {
    synchronized (orderEditLock) {
      if (orderEditChannel == null) {
        UserOrdersEditChannel result =
            new UserOrdersEditChannel(new UserOrdersEditChannel.Id("edit_orders"), getRequestIdGenerator());
        attach(result);
        orderEditChannel = result; // only once attached, so that a failed attach is retried
      }
      return orderEditChannel;
    }
  }

  private UserOrdersChannel getUserOrdersChannel(UserOrdersChannel.Id id) {
    return getOrAttach(userOrdersChannels, id, UserOrdersChannel::new);
  }

  private UserChangesChannel getUserChangesChannel(UserChangesChannel.Id id) {
    return getOrAttach(userChangesChannels, id, UserChangesChannel::new);
  }

  private UserTradesChannel getUserTradesChannel(UserTradesChannel.Id id) {
    return getOrAttach(userTradesChannels, id, UserTradesChannel::new);
  }
}
