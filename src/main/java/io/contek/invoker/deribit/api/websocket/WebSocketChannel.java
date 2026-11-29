package io.contek.invoker.deribit.api.websocket;

import io.contek.invoker.commons.websocket.*;
import io.contek.invoker.deribit.api.common._Error;
import io.contek.invoker.deribit.api.websocket.common.SubscriptionParams;
import io.contek.invoker.deribit.api.websocket.common.WebSocketRequest;
import io.contek.invoker.deribit.api.websocket.common.WebSocketSingleChannelMessage;
import io.contek.invoker.deribit.api.websocket.common.WebSocketSubscriptionConfirmation;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.annotation.Nullable;
import javax.annotation.concurrent.GuardedBy;
import javax.annotation.concurrent.ThreadSafe;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static io.contek.invoker.commons.websocket.SubscriptionState.*;
import static io.contek.invoker.deribit.api.websocket.common.constants.WebSocketOutboundKeys._subscribe;
import static io.contek.invoker.deribit.api.websocket.common.constants.WebSocketOutboundKeys._unsubscribe;

@ThreadSafe
public abstract class WebSocketChannel<Message extends WebSocketSingleChannelMessage<Data>, Data>
    extends BaseWebSocketChannel<WebSocketChannelId<Message>, Message, Data> {

  private static final Logger log = LogManager.getLogger(WebSocketChannel.class);

  private final String scope;
  private final WebSocketRequestIdGenerator requestIdGenerator;

  private final Object pendingRequestLock = new Object();
  // Written under pendingRequestLock; volatile so that messages take the lock only while a request is pending.
  private volatile WebSocketRequest<SubscriptionParams> pendingRequest;
  @GuardedBy("pendingRequestLock")
  private long replyDeadline;
  // Consecutive failed requests. Kept across disconnects, so that a rejected channel does not retry at once.
  @GuardedBy("pendingRequestLock")
  private int failures;
  @GuardedBy("pendingRequestLock")
  private long retryTime = System.nanoTime();

  protected WebSocketChannel(WebSocketChannelId<Message> id, String scope, WebSocketRequestIdGenerator requestIdGenerator) {
    super(id);
    this.scope = scope;
    this.requestIdGenerator = requestIdGenerator;
  }

  @Override
  protected final Data getData(Message message) {
    return message.params.data;
  }

  /** Returns null while waiting to retry: the channel stays UNSUBSCRIBED and is asked again on the next heartbeat. */
  @Nullable
  @Override
  protected final SubscriptionState subscribe(WebSocketSession session) {
    synchronized (pendingRequestLock) {
      if (System.nanoTime() - retryTime < 0) {
        return null;
      }
    }
    return sendSubscriptionRequest(session, getSubscribeMethod(), SUBSCRIBING);
  }

  @Override
  protected final SubscriptionState unsubscribe(WebSocketSession session) {
    return sendSubscriptionRequest(session, getUnsubscribeMethod(), UNSUBSCRIBING);
  }

  private SubscriptionState sendSubscriptionRequest(
      WebSocketSession session, String method, SubscriptionState pendingState) {
    synchronized (pendingRequestLock) {
      if (pendingRequest != null) {
        throw new IllegalStateException();
      }

      WebSocketChannelId<Message> id = getId();
      SubscriptionParams params = new SubscriptionParams();
      params.channels = List.of(id.getValue());

      WebSocketRequest<SubscriptionParams> request = new WebSocketRequest<>();
      request.id = requestIdGenerator.getNextRequestId(WebSocketSubscriptionConfirmation.class);
      request.method = method;
      request.params = params;
      session.send(request);
      pendingRequest = request;
      replyDeadline = System.nanoTime() + RetryDelay.nanos(failures);
    }

    return pendingState;
  }

  @Nullable
  @Override
  protected final SubscriptionState getState(AnyWebSocketMessage message) {
    if (pendingRequest == null) {
      return null;
    }

    synchronized (pendingRequestLock) {
      WebSocketRequest<SubscriptionParams> command = pendingRequest;
      if (command == null) {
        return null;
      }

      if (message instanceof WebSocketSubscriptionConfirmation confirmation
          && command.id != null && confirmation.id == command.id) {
        return onConfirmation(command, confirmation);
      }

      // Nothing ticks while a request is pending, so any message (at least the server heartbeats) checks the deadline.
      if (System.nanoTime() - replyDeadline < 0) {
        return null;
      }

      log.warn("No reply to {} request {} for {} in {} s.",
          command.method, command.id, getId(), TimeUnit.NANOSECONDS.toSeconds(RetryDelay.nanos(failures)));
      failures++; // wait longer for the next reply
      reset();
      return UNSUBSCRIBED; // safe for unsubscribe too: an active channel subscribes again
    }
  }

  @GuardedBy("pendingRequestLock")
  private SubscriptionState onConfirmation(
      WebSocketRequest<SubscriptionParams> command, WebSocketSubscriptionConfirmation confirmation) {
    reset();

    _Error error = confirmation.error;
    if (error != null && isAuthenticationError(error.code)) {
      throw new WebSocketIllegalMessageException(error.code + ": " + error.message);
    }

    if (command.method.equals(getUnsubscribeMethod())) {
      if (error != null) {
        log.warn("Unsubscribe from {} failed: {} {}.", getId(), error.code, error.message);
      }
      return UNSUBSCRIBED;
    }

    // Deribit also rejects a channel by leaving it out of the list of subscribed channels.
    if (error == null && confirmation.result != null && confirmation.result.contains(getId().getValue())) {
      failures = 0;
      return SUBSCRIBED;
    }

    long delay = RetryDelay.nanos(failures++);
    retryTime = System.nanoTime() + delay;
    log.warn("Subscribe to {} rejected, retrying in {} s: {}.",
        getId(), TimeUnit.NANOSECONDS.toSeconds(delay),
        error != null ? error.code + " " + error.message : "result " + confirmation.result);
    return UNSUBSCRIBED;
  }

  /** Errors that need a new authenticated connection: authorization_required, invalid_credentials, unauthorized. */
  private static boolean isAuthenticationError(int code) {
    return code == 10000 || code == 13004 || code == 13009;
  }

  @Override
  protected final void reset() {
    synchronized (pendingRequestLock) {
      pendingRequest = null;
    }
  }

  private String getSubscribeMethod() {
    return scope + '/' + _subscribe;
  }

  private String getUnsubscribeMethod() {
    return scope + '/' + _unsubscribe;
  }
}
