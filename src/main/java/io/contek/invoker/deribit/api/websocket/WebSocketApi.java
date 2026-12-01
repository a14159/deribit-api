package io.contek.invoker.deribit.api.websocket;

import io.contek.invoker.commons.actor.IActor;
import io.contek.invoker.commons.websocket.AnyWebSocketMessage;
import io.contek.invoker.commons.websocket.BaseWebSocketApi;
import io.contek.invoker.commons.websocket.IWebSocketAuthenticator;
import io.contek.invoker.commons.websocket.IWebSocketComponent;
import io.contek.invoker.commons.websocket.WebSocketCall;
import io.contek.invoker.commons.websocket.WebSocketContext;
import io.contek.invoker.security.ICredential;

import javax.annotation.concurrent.ThreadSafe;
import java.util.Map;
import java.util.function.BiFunction;

@ThreadSafe
public abstract class WebSocketApi extends BaseWebSocketApi {

  private final WebSocketContext context;
  private final WebSocketRequestIdGenerator requestIdGenerator;

  protected WebSocketApi(IActor actor, WebSocketContext context) {
    this(actor, context, new WebSocketMessageParser());
  }

  private WebSocketApi(IActor actor, WebSocketContext context, WebSocketMessageParser parser) {
    this(actor, context, parser, new WebSocketRequestIdGenerator(parser));
  }

  private WebSocketApi(
      IActor actor,
      WebSocketContext context,
      WebSocketMessageParser parser,
      WebSocketRequestIdGenerator requestIdGenerator) {
    super(
        actor,
        parser,
        actor.getCredential().isAnonymous()
            ? IWebSocketAuthenticator.noOp()
            : new WebSocketAuthenticator(
                actor.getCredential(), requestIdGenerator, actor.getClock()),
        new WebSocketLiveKeeper(requestIdGenerator));
    this.context = context;
    this.requestIdGenerator = requestIdGenerator;
  }

  public WebSocketRequestIdGenerator getRequestIdGenerator() {
    return requestIdGenerator;
  }

  /**
   * Returns the channel with the given ID, created and attached the first time. The map must be a plain,
   * non-concurrent one accessed only through this method, which guards it by its own monitor.
   *
   * <p>Attaching locks this API's components while that monitor is held. The heartbeat and the reader thread call
   * consumers under the same lock, so a consumer callback, or a thread holding a lock that one takes, must not call
   * this: it can deadlock.
   */
  protected final <Id, Channel extends IWebSocketComponent> Channel getOrAttach(
      Map<Id, Channel> channels, Id id, BiFunction<Id, WebSocketRequestIdGenerator, Channel> factory) {
    synchronized (channels) {
      return channels.computeIfAbsent(
          id,
          k -> {
            Channel result = factory.apply(k, requestIdGenerator);
            attach(result);
            return result;
          });
    }
  }

  @Override
  protected boolean detachesUnusedChannels() {
    return true;
  }

  @Override
  protected WebSocketCall createCall(ICredential credential) {
    return WebSocketCall.fromUrl(context.getBaseUrl() + "/ws/api/v2");
  }

  @Override
  protected final void checkErrorMessage(AnyWebSocketMessage message) {}
}
