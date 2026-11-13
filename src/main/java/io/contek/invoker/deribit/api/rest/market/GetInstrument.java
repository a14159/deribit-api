package io.contek.invoker.deribit.api.rest.market;

import io.contek.invoker.commons.actor.IActor;
import io.contek.invoker.commons.rest.RestContext;
import io.contek.invoker.commons.rest.RestParams;
import io.contek.invoker.deribit.api.common._Error;
import io.contek.invoker.deribit.api.common._Instrument;
import io.contek.invoker.deribit.api.rest.common.RestResponse;

import javax.annotation.concurrent.NotThreadSafe;

/** Instrument metadata by name, including expired and archived instruments. */
@NotThreadSafe
public final class GetInstrument extends MarketRestRequest<GetInstrument.Response> {

  private String instrumentName;

  GetInstrument(IActor actor, RestContext context) {
    super(actor, context);
  }

  @Override
  protected String getEndpointPath() {
    return "/api/v2/public/get_instrument";
  }

  /** Required instrument name; this lookup does not restrict results to active instruments. */
  public GetInstrument setInstrumentName(String instrumentName) {
    this.instrumentName = instrumentName;
    return this;
  }

  @Override
  protected RestParams getParams() {
    return RestParams.newBuilder().add("instrument_name", instrumentName).build();
  }

  @Override
  protected Class<Response> getResponseType() {
    return Response.class;
  }

  @NotThreadSafe
  public static final class Response extends RestResponse<_Instrument> {

    public _Error error;
  }
}
