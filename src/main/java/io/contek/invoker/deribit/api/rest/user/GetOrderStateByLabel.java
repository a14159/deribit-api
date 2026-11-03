package io.contek.invoker.deribit.api.rest.user;

import io.contek.invoker.commons.actor.IActor;
import io.contek.invoker.commons.rest.RestContext;
import io.contek.invoker.commons.rest.RestMethod;
import io.contek.invoker.commons.rest.RestParams;
import io.contek.invoker.deribit.api.common._Order;
import io.contek.invoker.deribit.api.rest.common.RestResponse;

import javax.annotation.concurrent.NotThreadSafe;
import java.util.List;

import static io.contek.invoker.commons.rest.RestMethod.GET;
import static java.util.Objects.requireNonNull;

/** Recent orders with a label: open orders and orders closed within the last 30 minutes. */
@NotThreadSafe
public final class GetOrderStateByLabel extends UserRestRequest<GetOrderStateByLabel.Response> {

  private String currency;
  private String label;

  GetOrderStateByLabel(IActor actor, RestContext context) {
    super(actor, context);
  }

  public GetOrderStateByLabel setCurrency(String currency) {
    this.currency = currency;
    return this;
  }

  public GetOrderStateByLabel setLabel(String label) {
    this.label = label;
    return this;
  }

  @Override
  protected Class<Response> getResponseType() {
    return Response.class;
  }

  @Override
  protected RestMethod getMethod() {
    return GET;
  }

  @Override
  protected String getEndpointPath() {
    return "/api/v2/private/get_order_state_by_label";
  }

  @Override
  protected RestParams getParams() {
    RestParams.Builder builder = RestParams.newBuilder();

    requireNonNull(currency);
    builder.add("currency", currency);
    requireNonNull(label);
    builder.add("label", label);

    return builder.build();
  }

  @NotThreadSafe
  public static final class Response extends RestResponse<List<_Order>> {}
}
