package io.quarkiverse.cxf.deployment.test;

import jakarta.jws.WebMethod;
import jakarta.jws.WebService;

import org.assertj.core.api.Assertions;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkiverse.cxf.annotation.CXFClient;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * Makes sure that the messages about TLS options unsupported by {@code URLConnectionHTTPConduitFactory}
 * mention the {@code quarkus.tls.*} key of the TLS configuration actually used by the client
 * rather than one derived from the client name.
 */
public class TlsConfigurationNameInMessagesTest {

    @RegisterExtension
    public static final QuarkusExtensionTest test = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(HelloService.class))

            /* TLS configuration used via quarkus.cxf.client."my.client".tls-configuration-name */
            .overrideConfigKey("quarkus.tls.\"my.tls\".trust-all", "true")

            /* TLS configuration used via the global quarkus.cxf.client.tls-configuration-name */
            .overrideConfigKey("quarkus.tls.\"global.tls\".trust-all", "true")
            .overrideConfigKey("quarkus.cxf.client.tls-configuration-name", "global.tls")

            /* Client with its own TLS configuration */
            .overrideConfigKey("quarkus.cxf.client.\"my.client\".client-endpoint-url", "https://localhost:8444/services/hello")
            .overrideConfigKey("quarkus.cxf.client.\"my.client\".service-interface", HelloService.class.getName())
            .overrideConfigKey("quarkus.cxf.client.\"my.client\".http-conduit-factory", "URLConnectionHTTPConduitFactory")
            .overrideConfigKey("quarkus.cxf.client.\"my.client\".tls-configuration-name", "my.tls")

            /* Client falling back to the global TLS configuration */
            .overrideConfigKey("quarkus.cxf.client.globalTlsClient.client-endpoint-url",
                    "https://localhost:8444/services/hello")
            .overrideConfigKey("quarkus.cxf.client.globalTlsClient.service-interface", HelloService.class.getName())
            .overrideConfigKey("quarkus.cxf.client.globalTlsClient.http-conduit-factory", "URLConnectionHTTPConduitFactory")

            /* Client using the default TLS configuration */
            .overrideConfigKey("quarkus.tls.trust-all", "true")
            .overrideConfigKey("quarkus.cxf.client.defaultTlsClient.client-endpoint-url",
                    "https://localhost:8444/services/hello")
            .overrideConfigKey("quarkus.cxf.client.defaultTlsClient.service-interface", HelloService.class.getName())
            .overrideConfigKey("quarkus.cxf.client.defaultTlsClient.http-conduit-factory", "URLConnectionHTTPConduitFactory")
            .overrideConfigKey("quarkus.cxf.client.defaultTlsClient.tls-configuration-name", "<default>");

    @CXFClient("my.client")
    HelloService myClient;

    @CXFClient("globalTlsClient")
    HelloService globalTlsClient;

    @CXFClient("defaultTlsClient")
    HelloService defaultTlsClient;

    @Test
    void clientTlsConfigurationName() {
        Assertions.assertThatThrownBy(() -> myClient.hello("Doe"))
                .rootCause()
                .hasMessageContaining("does not support quarkus.tls.\"my.tls\".trust-all");
    }

    @Test
    void globalTlsConfigurationName() {
        Assertions.assertThatThrownBy(() -> globalTlsClient.hello("Doe"))
                .rootCause()
                .hasMessageContaining("does not support quarkus.tls.\"global.tls\".trust-all");
    }

    @Test
    void defaultTlsConfigurationName() {
        Assertions.assertThatThrownBy(() -> defaultTlsClient.hello("Doe"))
                .rootCause()
                .hasMessageContaining("does not support quarkus.tls.trust-all");
    }

    @WebService
    public interface HelloService {

        @WebMethod
        String hello(String person);

    }

}
