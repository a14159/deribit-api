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
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.annotation.concurrent.GuardedBy;
import javax.annotation.concurrent.ThreadSafe;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

@ThreadSafe
final class WebSocketMessageParser extends WebSocketTextMessageParser {

  private static final Logger log = LogManager.getLogger(WebSocketMessageParser.class);
  private static final int MAX_UNKNOWN_RESPONSE_TYPES = 20;
  private static final String CHANNEL_KEY = "\"channel\":\"";
  private static final String RESPONSE_PREFIX = "{\"jsonrpc\":\"2.0\",\"id\":";
  private static final int MAX_ID_DIGITS = 10; // Integer.MAX_VALUE

  private final PendingRequests pendingRequests = new PendingRequests();
  @GuardedBy("this")
  private final List<WebSocketChannel<?, ?>> channels = new ArrayList<>();

  // Copy-on-write so the reader thread routes without locking; written under this parser's monitor.
  private volatile Set<String> fullTickerChannels = Set.of();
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
  public synchronized void register(IWebSocketComponent component) {
    if (component instanceof WebSocketChannel<?, ?> channel) {
      channels.add(channel);
      updateRegisteredChannels();
    }
  }

  @Override
  public synchronized void unregister(IWebSocketComponent component) {
    if (component instanceof WebSocketChannel<?, ?> channel && channels.remove(channel)) {
      updateRegisteredChannels();
    }
  }

  @GuardedBy("this")
  private void updateRegisteredChannels() {
    Map<String, Class<? extends WebSocketInboundMessage>> types = new LinkedHashMap<>();
    Set<String> fullTickers = new HashSet<>();
    for (WebSocketChannel<?, ?> channel : channels) {
      String name = channel.getId().getValue();
      // As on the tree path, a full ticker subscription takes the messages of a channel shared with a light one.
      if (channel instanceof UserFullTickersChannel) {
        types.put(name, channel.getMessageType());
        fullTickers.add(name);
      } else {
        types.putIfAbsent(name, channel.getMessageType());
      }
    }
    fullTickerChannels = fullTickers;
    RegisteredChannel[] updated = new RegisteredChannel[types.size()];
    int i = 0;
    for (Map.Entry<String, Class<? extends WebSocketInboundMessage>> type : types.entrySet()) {
      updated[i++] = new RegisteredChannel(type.getKey(), type.getValue());
    }
    registeredChannels = updated;
  }

  @Override
  protected AnyWebSocketMessage fromText(String text) {
    // Responses first: they have no channel key, so findRegisteredType would scan the whole text for nothing.
    int id = readResponseId(text);
    if (id >= 0) {
      return toResponseMessage(id, text);
    }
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
    // fastjson2 reads an integer in int range as an Integer. Others would be narrowed or fail in getIntValue.
    if (obj.get("id") instanceof Integer treeId) {
      return toResponseMessage(treeId, obj);
    }
    // An error the server could not tie to a request, with a null ID or none, as for a request it could not read. An ID
    // that is not an int is not one of ours either.
    return handleResponseWithoutValidId(text);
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

  /**
   * Returns the ID of a response that starts the way Deribit writes them, as {@code {"jsonrpc":"2.0","id":} and a
   * non-negative int followed by a comma or brace, or -1 for any other text, which takes the general path. Only that
   * position is read: an {@code "id"} key elsewhere could be nested.
   */
  private static int readResponseId(String text) {
    if (!text.startsWith(RESPONSE_PREFIX)) {
      return -1;
    }
    int from = RESPONSE_PREFIX.length();
    int limit = Math.min(text.length(), from + MAX_ID_DIGITS);
    long id = 0;
    int i = from;
    for (; i < limit; i++) {
      char c = text.charAt(i);
      if (c < '0' || c > '9') {
        break;
      }
      id = id * 10 + (c - '0');
    }
    if (i == from || i == text.length() || id > Integer.MAX_VALUE) {
      return -1;
    }
    char next = text.charAt(i);
    return next == ',' || next == '}' ? (int) id : -1;
  }

  /** Parses a response once, straight into the type of its request. */
  private WebSocketResponse<?> toResponseMessage(int id, String text) {
    Class<? extends WebSocketResponse<?>> type = removePendingType(id);
    if (type == null) {
      return handleUnknownResponseType(id, text);
    }
    WebSocketResponse<?> response = JSON.parseObject(text, type);
    if (response.id != id) { // only a duplicate id key could get here
      throw new IllegalStateException("Response id " + response.id + " was read as " + id + ": " + text);
    }
    return response;
  }

  /** Parses a response whose ID was read from its JSON tree: any int, as IDs turn negative after 2^31 requests. */
  private WebSocketResponse<?> toResponseMessage(int id, JSONObject obj) {
    Class<? extends WebSocketResponse<?>> type = removePendingType(id);
    if (type == null) {
      return handleUnknownResponseType(id, obj);
    }
    return obj.toJavaObject(type);
  }

  /** Each response removes its ID once, so a repeated or unknown one finds null. */
  private Class<? extends WebSocketResponse<?>> removePendingType(int id) {
    synchronized (pendingRequests) {
      return pendingRequests.remove(id);
    }
  }

  /** @param message the response, as text or as a JSON tree, for the log */
  private WebSocketResponse<?> handleUnknownResponseType(int id, Object message) {
    int count = countUndeliverableResponse();
    log.warn("Expected response type not found for id {} ({}/{}); message: {}",
        id, count, MAX_UNKNOWN_RESPONSE_TYPES, message);

    if (count == MAX_UNKNOWN_RESPONSE_TYPES) {
      throw new IllegalStateException(
          "Expected response type not found " + MAX_UNKNOWN_RESPONSE_TYPES + " times; last id: " + id);
    }
    return IgnoredWebSocketResponse.INSTANCE;
  }

  private WebSocketResponse<?> handleResponseWithoutValidId(String message) {
    int count = countUndeliverableResponse();
    log.warn("Response without a valid id ({}/{}); message: {}", count, MAX_UNKNOWN_RESPONSE_TYPES, message);

    if (count == MAX_UNKNOWN_RESPONSE_TYPES) {
      throw new IllegalStateException(
          "Expected response type not found " + MAX_UNKNOWN_RESPONSE_TYPES + " times; last one without a valid id");
    }
    return IgnoredWebSocketResponse.INSTANCE;
  }

  /**
   * Counts a response that no request will get, whether its ID is unknown, missing or not an int, and returns its
   * number. The count starts again after MAX_UNKNOWN_RESPONSE_TYPES, at which the caller throws, which closes the
   * connection.
   */
  private int countUndeliverableResponse() {
    synchronized (pendingRequests) {
      int count = ++unknownResponseTypes;
      if (count == MAX_UNKNOWN_RESPONSE_TYPES) {
        unknownResponseTypes = 0;
      }
      return count;
    }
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
      if (fullTickerChannels.contains(channel)) {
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

  /**
   * Response types by request ID. IDs are sequential, so a request keeps its slot until its response arrives or
   * CAPACITY newer requests have been registered, whether or not those were answered. The request rate is not limited
   * here: the capacity covers the longest wait for a reply (40 s, see RetryDelay) at up to 400 requests per second on
   * one connection; at higher rates a reply that slow is lost. Callers must hold this object's monitor.
   */
  private static final class PendingRequests {
    private static final int CAPACITY = 16384; // power of two
    private static final int MASK = CAPACITY - 1;

    private final int[] ids = new int[CAPACITY];
    @SuppressWarnings("unchecked")
    private final Class<? extends WebSocketResponse<?>>[] types =
        (Class<? extends WebSocketResponse<?>>[]) new Class<?>[CAPACITY];

    @GuardedBy("this")
    void put(int id, Class<? extends WebSocketResponse<?>> type) {
      int index = id & MASK;
      ids[index] = id;
      types[index] = type;
    }

    @GuardedBy("this")
    Class<? extends WebSocketResponse<?>> remove(int id) {
      int index = id & MASK;
      if (ids[index] != id) {
        return null;
      }
      Class<? extends WebSocketResponse<?>> type = types[index];
      types[index] = null; // marks the slot as free; its ID stays on purpose, as a null type already means unknown
      return type;
    }
  }

  private record RegisteredChannel(String channel, Class<? extends WebSocketInboundMessage> type) {}

  private static final class IgnoredWebSocketResponse extends WebSocketResponse<Object> {
    private static final IgnoredWebSocketResponse INSTANCE = new IgnoredWebSocketResponse();
  }
}
