package io.quarkiverse.cxf.vertx.http.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.URI;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import org.apache.cxf.bus.extension.ExtensionManagerBus;
import org.apache.cxf.endpoint.Client;
import org.apache.cxf.endpoint.ClientCallback;
import org.apache.cxf.interceptor.ClientOutFaultObserver;
import org.apache.cxf.message.Exchange;
import org.apache.cxf.message.ExchangeImpl;
import org.apache.cxf.message.Message;
import org.apache.cxf.message.MessageImpl;
import org.apache.cxf.phase.Phase;
import org.apache.cxf.phase.PhaseInterceptorChain;
import org.junit.jupiter.api.Test;

import io.quarkiverse.cxf.vertx.http.client.VertxHttpClientHTTPConduit.RequestBodyHandler.Mode;
import io.quarkiverse.cxf.vertx.http.client.VertxHttpClientHTTPConduit.TimeoutSpec;

class AsyncModeTest {
    private static final URI URL = URI.create("http://localhost/services/hello");

    @Test
    void checkedExceptionPassedUnchanged() throws Exception {
        final IOException failure = new IOException("Expected");
        final Fixture fixture = new Fixture();
        fixture.fail(failure);

        assertThat(fixture.out.getContent(Exception.class)).isSameAs(failure);
        assertThat(fixture.out.get(Exception.class)).isSameAs(failure);
        assertThatThrownBy(fixture::result)
                .isInstanceOf(ExecutionException.class)
                .cause()
                .isSameAs(failure);
    }

    @Test
    void runtimeExceptionPassedUnchanged() throws Exception {
        final RuntimeException failure = new IllegalStateException("Expected");
        final Fixture fixture = new Fixture();
        fixture.fail(failure);

        assertThat(fixture.out.getContent(Exception.class)).isSameAs(failure);
        assertThat(fixture.out.get(Exception.class)).isSameAs(failure);
        assertThatThrownBy(fixture::result)
                .isInstanceOf(ExecutionException.class)
                .cause()
                .isSameAs(failure);
    }

    /**
     * Make sure that the caller is notified even if the response handling fails with an {@link Error},
     * see <a href="https://github.com/quarkiverse/quarkus-cxf/issues/2487">#2487</a>.
     */
    @Test
    void errorWrapped() throws Exception {
        final Error failure = new AssertionError("Expected");
        final Fixture fixture = new Fixture();
        fixture.fail(failure);

        final Exception content = fixture.out.getContent(Exception.class);
        assertThat(content)
                .isExactlyInstanceOf(IOException.class)
                .hasMessage("Unable to receive HTTP response from " + URL)
                .cause()
                .isSameAs(failure);
        assertThat(fixture.out.get(Exception.class)).isSameAs(content);
        assertThatThrownBy(fixture::result)
                .isInstanceOf(ExecutionException.class)
                .cause()
                .isSameAs(content);
    }

    private static class Fixture {
        final Exchange exchange = new ExchangeImpl();
        final Message out = new MessageImpl();
        final ClientCallback callback = new ClientCallback();

        Fixture() {
            exchange.put(ClientCallback.class, callback);
            exchange.setOutMessage(out);
            out.setExchange(exchange);
            out.put(Message.INBOUND_MESSAGE, Boolean.FALSE);
            out.put(Message.INVOCATION_CONTEXT, Map.of(Client.RESPONSE_CONTEXT, new HashMap<String, Object>()));
        }

        /**
         * Lets the asynchronous response handling fail with the given {@code failure}
         * in the same way as {@link Mode.Async#responseReady(VertxHttpClientHTTPConduit.Result)} does
         * on the worker thread.
         *
         * @param failure the failure of the response handling
         */
        void fail(Throwable failure) {
            final ExtensionManagerBus bus = new ExtensionManagerBus();
            try {
                final PhaseInterceptorChain chain = new PhaseInterceptorChain(new TreeSet<Phase>());
                /* The same kind of fault observer as ClientImpl sets for the out chain */
                chain.setFaultObserver(new ClientOutFaultObserver(bus));
                out.setInterceptorChain(chain);
                /* The out chain has finished before the response arrives */
                chain.doIntercept(out);
                new Mode.Async(new TimeoutSpec(1000L, 1000L, URL), event -> {
                }, out).responseFailedOnWorkerThread(failure);
            } finally {
                bus.shutdown(true);
            }
        }

        /**
         * @return the result of the call
         * @throws Exception an {@link ExecutionException} if the call failed
         *         or a {@link java.util.concurrent.TimeoutException} if the caller was not notified
         */
        Object[] result() throws Exception {
            return callback.get(5, TimeUnit.SECONDS);
        }
    }
}
