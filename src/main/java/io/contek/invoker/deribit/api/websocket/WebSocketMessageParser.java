package io.contek.invoker.deribit.api.websocket;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import io.contek.invoker.commons.websocket.AnyWebSocketMessage;
import io.contek.invoker.commons.websocket.IWebSocketComponent;
import io.contek.invoker.commons.websocket.WebSocketTextMessageParser;
import io.contek.invoker.deribit.api.websocket.common.WebSocketHeartbeat;
import io.contek.invoker.deribit.api.websocket.common.WebSocketInboundMessage;
import io.contek.invoker.deribit.api.websocket.common.WebSocketResponse;
import io.contek.invoker.deribit.api.websocket.common.constants.WebSocketChannelKeys;
import io.contek.invoker.deribit.api.websocket.market.BookSnapshotChannel;
import io.contek.invoker.deribit.api.websocket.market.TradesChannel;
import io.contek.invoker.deribit.api.websocket.user.*;
import is.fm.util.collections.ExpiringIntMap;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.annotation.concurrent.GuardedBy;
import javax.annotation.concurrent.ThreadSafe;
import java.util.Arrays;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

@ThreadSafe
final class WebSocketMessageParser extends WebSocketTextMessageParser {

  private static final Logger log = LogManager.getLogger(WebSocketMessageParser.class);
  private static final int MAX_UNKNOWN_RESPONSE_TYPES = 20;
  private static final String CHANNEL_KEY = "\"channel\":\"";

  private final ExpiringIntMap<Class<? extends WebSocketResponse<?>>> pendingRequests = new ExpiringIntMap<>(129);
  private final Set<String> fullTickerChannels = ConcurrentHashMap.newKeySet();

  private volatile boolean hasFullTickerChannels;
  // Copy-on-write so the reader thread routes without locking; written under this parser's monitor.
  private volatile RegisteredChannel[] registeredChannels = new RegisteredChannel[0];

  @GuardedBy("pendingRequests")
  private int requestIdCount;
  @GuardedBy("pendingRequests")
  private int unknownResponseTypes;

  public int register(Class<? extends WebSocketResponse<?>> type) {
    synchronized (pendingRequests) {
      int id = ++requestIdCount;
      pendingRequests.put(id, type);
      return id;
    }
  }

  @Override
  public void register(IWebSocketComponent component) {
    if (component instanceof UserFullTickersChannel channel) {
      fullTickerChannels.add(channel.getId().getValue());
      hasFullTickerChannels = true;
    }
    if (component instanceof WebSocketChannel<?, ?> channel) {
      registerChannel(channel.getId().getValue(), channel.getMessageType());
    }
  }

  private synchronized void registerChannel(String channel, Class<? extends WebSocketInboundMessage> type) {
    RegisteredChannel[] current = registeredChannels;
    for (int i = 0; i < current.length; i++) {
      if (current[i].channel.equals(channel)) {
        // As on the tree path, a full ticker subscription takes the messages of a channel shared with a light one.
        if (type == UserFullTickersChannel.Message.class) {
          RegisteredChannel[] updated = current.clone();
          updated[i] = new RegisteredChannel(channel, type);
          registeredChannels = updated;
        }
        return;
      }
    }
    RegisteredChannel[] updated = Arrays.copyOf(current, current.length + 1);
    updated[current.length] = new RegisteredChannel(channel, type);
    registeredChannels = updated;
  }

  @Override
  protected AnyWebSocketMessage fromText(String text) {
    Class<? extends WebSocketInboundMessage> type = findRegisteredType(text);
    if (type != null) {
      return JSON.parseObject(text, type);
    }
    JSONObject obj = JSON.parseObject(text);
    if (obj.containsKey("params")) {
      if (obj.containsKey("method") && obj.get("method").toString().equals("heartbeat"))
        return new WebSocketHeartbeat();
      return toDataMessage(obj);
    }
    if (obj.containsKey("id")) {
      return toResponseMessage(obj);
    }

    throw new IllegalArgumentException(text);
  }

  /**
   * Returns the message class of the registered channel this subscription message is for, so it is parsed once
   * straight into that class, or null to build the JSON tree first. String values cannot contain the key unescaped.
   * Responses, heartbeats, unregistered channels and a key spaced differently find no match and take the tree path,
   * as does a nested channel key ahead of params.channel unless its value is itself a registered channel.
   */
  private Class<? extends WebSocketInboundMessage> findRegisteredType(String text) {
    RegisteredChannel[] channels = registeredChannels;
    if (channels.length == 0) {
      return null;
    }
    int key = text.indexOf(CHANNEL_KEY);
    if (key < 0) {
      return null;
    }
    int from = key + CHANNEL_KEY.length();
    for (RegisteredChannel channel : channels) {
      int end = from + channel.channel.length();
      if (end < text.length() && text.charAt(end) == '"' && text.startsWith(channel.channel, from)) {
        return channel.type;
      }
    }
    return null;
  }

  private WebSocketResponse<?> toResponseMessage(JSONObject obj) {
    int id = obj.getIntValue("id");
    Class<? extends WebSocketResponse<?>> type;
    synchronized (pendingRequests) {
      type = pendingRequests.remove(id);
    }
    if (type == null) {
      return handleUnknownResponseType(id, obj);
    }
    return obj.toJavaObject(type);
  }

  private WebSocketResponse<?> handleUnknownResponseType(int id, JSONObject message) {
    final int count;
    synchronized (pendingRequests) {
      count = ++unknownResponseTypes;
      if (count == MAX_UNKNOWN_RESPONSE_TYPES) {
        unknownResponseTypes = 0;
      }
    }

    log.warn("Expected response type not found for id {} ({}/{}); message: {}",
        id, count, MAX_UNKNOWN_RESPONSE_TYPES, message);

    if (count == MAX_UNKNOWN_RESPONSE_TYPES) {
      throw new IllegalStateException(
          "Expected response type not found " + MAX_UNKNOWN_RESPONSE_TYPES + " times; last id: " + id);
    }

    return IgnoredWebSocketResponse.INSTANCE;
  }

  private WebSocketInboundMessage toDataMessage(JSONObject obj) {
    final JSONObject params = obj.getJSONObject("params");
    final String channel = params.get("channel").toString();
    if (channel.startsWith(WebSocketChannelKeys._user_trades)) {
      return obj.toJavaObject(UserTradesChannel.Message.class);
    }
    if (channel.startsWith(WebSocketChannelKeys._user_orders)) {
      return obj.toJavaObject(UserOrdersChannel.Message.class);
    }
    if (channel.startsWith(WebSocketChannelKeys._tickers)) {
      if (hasFullTickerChannels && fullTickerChannels.contains(channel)) {
        return obj.toJavaObject(UserFullTickersChannel.Message.class);
      }
      return obj.toJavaObject(UserTickersChannel.Message.class);
    }
    if (channel.startsWith(WebSocketChannelKeys._book)) {
      JSONObject data = params.getJSONObject("data");
      if (data.containsKey("type")) {
        return obj.toJavaObject(UserBookChangeChannel.Message.class);
      }
      return obj.toJavaObject(BookSnapshotChannel.Message.class);
    }
    if (channel.startsWith(WebSocketChannelKeys._user_changes)) {
      return obj.toJavaObject(UserChangesChannel.Message.class);
    }
    if (channel.startsWith(WebSocketChannelKeys._trades)) {
      return obj.toJavaObject(TradesChannel.Message.class);
    }

    throw new IllegalArgumentException(obj.toString());
  }

  private record RegisteredChannel(String channel, Class<? extends WebSocketInboundMessage> type) {}

  private static final class IgnoredWebSocketResponse extends WebSocketResponse<Object> {
    private static final IgnoredWebSocketResponse INSTANCE = new IgnoredWebSocketResponse();
  }
}
