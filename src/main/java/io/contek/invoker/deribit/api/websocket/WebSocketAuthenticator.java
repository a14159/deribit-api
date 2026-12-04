package io.contek.invoker.deribit.api.websocket;

import io.contek.invoker.commons.websocket.AnyWebSocketMessage;
import io.contek.invoker.commons.websocket.IWebSocketAuthenticator;
import io.contek.invoker.commons.websocket.WebSocketAuthenticationException;
import io.contek.invoker.commons.websocket.WebSocketSession;
import io.contek.invoker.deribit.api.common._Error;
import io.contek.invoker.deribit.api.websocket.common.WebSocketRequest;
import io.contek.invoker.deribit.api.websocket.user.WebSocketAuthenticationConfirmation;
import io.contek.invoker.security.ICredential;
import is.fm.util.BaseEncoding;
import is.fm.util.Encoder;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.annotation.concurrent.NotThreadSafe;
import javax.annotation.concurrent.ThreadSafe;
import java.time.Clock;
import java.util.Random;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static io.contek.invoker.deribit.api.websocket.common.constants.WebSocketAuthGrantTypeKeys._client_signature;

@ThreadSafe
final class WebSocketAuthenticator implements IWebSocketAuthenticator {

  private static final Logger log = LogManager.getLogger(WebSocketAuthenticator.class);
  private static final Encoder ENCODING = BaseEncoding.base32Hex().lowerCase().omitPadding();
  private static final Random random = new Random();

  private final ICredential credential;
  private final WebSocketRequestIdGenerator requestIdGenerator;
  private final Clock clock;

  private final AtomicReference<WebSocketRequest<AuthParams>> pendingRequestHolder = new AtomicReference<>();
  private final AtomicBoolean authenticated = new AtomicBoolean();

  // Unanswered requests on this connection. Commons calls this object one call at a time (see IWebSocketAuthenticator).
  private int failures;
  private long replyDeadline;

  WebSocketAuthenticator(ICredential credential, WebSocketRequestIdGenerator requestIdGenerator, Clock clock) {
    this.credential = credential;
    this.requestIdGenerator = requestIdGenerator;
    this.clock = clock;
  }

  @Override
  public void handshake(WebSocketSession session) {
    if (credential.isAnonymous()) {
      return;
    }

    String clientId = credential.getApiKeyId();
    String timestamp = Long.toString(clock.instant().toEpochMilli());
    String nonce = getNonce();
    String data = "";

    String payload = timestamp + "\n" + nonce + "\n" + data;
    String signature = credential.sign(payload);

    AuthParams params = new AuthParams();
    params.grant_type = _client_signature;
    params.client_id = clientId;
    params.timestamp = timestamp;
    params.nonce = nonce;
    params.data = data;
    params.signature = signature;

    WebSocketRequest<AuthParams> request = new WebSocketRequest<>();
    request.id = requestIdGenerator.getNextRequestId(WebSocketAuthenticationConfirmation.class);
    request.method = "public/auth";
    request.params = params;

    log.debug("Requesting authentication for {}.", credential.getApiKeyId());
    session.send(request);
    pendingRequestHolder.set(request);
    replyDeadline = System.nanoTime() + RetryDelay.nanos(failures);
  }

  /** Checked on every heartbeat, which sends another request if this one is given up. */
  @Override
  public boolean isPending() {
    WebSocketRequest<AuthParams> request = pendingRequestHolder.get();
    if (request == null) {
      return false;
    }
    if (System.nanoTime() - replyDeadline < 0) {
      return true;
    }

    log.warn("No reply to authentication request {} in {} s.",
        request.id, TimeUnit.NANOSECONDS.toSeconds(RetryDelay.nanos(failures)));
    failures++; // wait longer for the next reply
    pendingRequestHolder.set(null);
    return false;
  }

  @Override
  public boolean isCompleted() {
    return credential.isAnonymous() || authenticated.get();
  }

  @Override
  public void onMessage(AnyWebSocketMessage message, WebSocketSession session) {
    if (isCompleted()) {
      return;
    }

    if (!(message instanceof WebSocketAuthenticationConfirmation response)) {
      return;
    }

    log.debug("Receiving authentication confirmation message");

    WebSocketRequest<AuthParams> request = pendingRequestHolder.get();
    if (request == null) {
      return;
    }

    if (request.id == null || response.id != request.id) {
      return;
    }

    pendingRequestHolder.set(null);
    if (response.error != null) {
      _Error error = response.error;
      throw new WebSocketAuthenticationException(error.code + ": " + error.message);
    }

    authenticated.set(true);
    log.debug("Authentication for {} completed.", credential.getApiKeyId());
  }

  @Override
  public void afterDisconnect() {
    pendingRequestHolder.set(null);
    authenticated.set(false);
    failures = 0;
  }

  private String getNonce() {
    byte[] bytes = new byte[8];
    while (true) {
      random.nextBytes(bytes);
      String encoded = ENCODING.encode(bytes);
      if (encoded.length() >= 8) {
        return encoded.substring(0, 8);
      }
    }
  }

  @NotThreadSafe
  public static final class AuthParams {

    public String grant_type;
    public String client_id;
    public String timestamp;
    public String nonce;
    public String data;
    public String signature;
  }
}
