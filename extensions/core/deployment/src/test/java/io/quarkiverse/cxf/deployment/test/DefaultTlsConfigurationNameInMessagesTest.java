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
 * mention {@code quarkus.tls.*} rather than {@code quarkus.tls.<default>.*}
 * if the client uses the default TLS configuration set via the global
 * {@code quarkus.cxf.client.tls-configuration-name}.
 */
public class DefaultTlsConfigurationNameInMessagesTest {

    @RegisterExtension
    public static final QuarkusExtensionTest test = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(HelloService.class))
            .overrideConfigKey("quarkus.tls.trust-all", "true")
            .overrideConfigKey("quarkus.cxf.client.tls-configuration-name", "<default>")
            .overrideConfigKey("quarkus.cxf.client.hello.client-endpoint-url", "https://localhost:8444/services/hello")
            .overrideConfigKey("quarkus.cxf.client.hello.service-interface", HelloService.class.getName())
            .overrideConfigKey("quarkus.cxf.client.hello.http-conduit-factory", "URLConnectionHTTPConduitFactory");

    @CXFClient("hello")
    HelloService hello;

    @Test
    void defaultTlsConfigurationName() {
        Assertions.assertThatThrownBy(() -> hello.hello("Doe"))
                .rootCause()
                .hasMessageContaining("does not support quarkus.tls.trust-all");
    }

    @WebService
    public interface HelloService {

        @WebMethod
        String hello(String person);

    }

}
