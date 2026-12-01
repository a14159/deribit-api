package io.contek.invoker.deribit.api.rest.common;

import javax.annotation.concurrent.NotThreadSafe;

/** The body of a failed request, for {@code RestErrorException.getResponse().getAs(RestError.class)}. */
@NotThreadSafe
public final class RestError extends RestResponse<Object> {}
